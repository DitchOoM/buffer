package com.ditchoom.buffer

import com.ditchoom.buffer.cinterop.buf_indexof_int
import com.ditchoom.buffer.cinterop.buf_indexof_int_aligned
import com.ditchoom.buffer.cinterop.buf_indexof_long
import com.ditchoom.buffer.cinterop.buf_indexof_long_aligned
import com.ditchoom.buffer.cinterop.buf_indexof_short
import com.ditchoom.buffer.cinterop.buf_indexof_short_aligned
import com.ditchoom.buffer.cinterop.buf_mismatch
import com.ditchoom.buffer.cinterop.buf_xor_mask
import com.ditchoom.buffer.cinterop.buf_xor_mask_copy
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.LongVar
import kotlinx.cinterop.ShortVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kotlinx.cinterop.usePinned
import platform.Foundation.NSMakeRange
import platform.Foundation.NSMutableData
import platform.Foundation.NSString
import platform.Foundation.create
import platform.Foundation.replaceBytesInRange
import platform.Foundation.subdataWithRange
import platform.posix.memchr
import platform.posix.memcmp
import platform.posix.memcpy
import platform.posix.memmove
import platform.posix.memset

/**
 * Buffer implementation backed by NSMutableData (Apple native memory).
 *
 * This buffer provides direct access to native memory via [nativeAddress] and can be
 * passed to Apple APIs expecting NSData or NSMutableData (since NSMutableData extends NSData).
 *
 * For buffers backed by Kotlin ByteArray (managed memory), use [ByteArrayBuffer] instead.
 *
 * @property data The underlying NSMutableData instance.
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, UnsafeNumber::class)
class MutableDataBuffer private constructor(
    val data: NSMutableData,
    private val bytePointer: CPointer<ByteVar>,
    override val capacity: Int,
    override val byteOrder: ByteOrder,
    internal val ownsData: Boolean,
) : PlatformBuffer,
    Parcelable,
    NativeMemoryAccess {
    private var position: Int = 0
    private var limit: Int = capacity

    /** Standard constructor wrapping an NSMutableData. */
    @Suppress("UNCHECKED_CAST")
    constructor(data: NSMutableData, byteOrder: ByteOrder) : this(
        data = data,
        bytePointer = data.mutableBytes as CPointer<ByteVar>,
        capacity = data.length.toInt(),
        byteOrder = byteOrder,
        ownsData = true,
    )

    /**
     * Wraps an externally-owned CPointer as a buffer without NSMutableData.
     * The buffer does NOT own the memory — no cleanup on GC.
     * A dummy NSMutableData is created to preserve public API compatibility,
     * but all operations use [bytePointer] directly.
     */
    internal constructor(externalPointer: CPointer<ByteVar>, size: Int, byteOrder: ByteOrder) : this(
        data = NSMutableData.create(length = 0u)!!,
        bytePointer = externalPointer,
        capacity = size,
        byteOrder = byteOrder,
        ownsData = false,
    )

    /**
     * The native memory address for C interop.
     * Can be used with Kotlin/Native's CPointer APIs or passed to native code.
     */
    override val nativeAddress: Long get() = bytePointer.toLong()

    /**
     * The size of the native memory region in bytes.
     */
    override val nativeSize: Long get() = capacity.toLong()

    // region Read operations

    override fun resetForRead() {
        limit = position
        position = 0
    }

    override fun setLimit(limit: Int) {
        checkLimitBounds(limit, capacity)
        this.limit = limit
        if (position > limit) position = limit
    }

    private fun requireReadable(needed: Int) {
        if (position + needed > limit) {
            throw BufferUnderflowException(
                "read of $needed byte(s) at position $position exceeds limit $limit",
            )
        }
    }

    private fun requireIndex(
        index: Int,
        needed: Int,
    ) {
        if (index < 0 || index + needed > limit) {
            throw BufferUnderflowException(
                "absolute read of $needed byte(s) at index $index exceeds limit $limit",
            )
        }
    }

    override fun readByte(): Byte {
        requireReadable(1)
        return bytePointer[position++]
    }

    override fun get(index: Int): Byte {
        requireIndex(index, 1)
        return bytePointer[index]
    }

    override fun getShort(index: Int): Short {
        requireIndex(index, 2)
        val ptr = (bytePointer + index)!!.reinterpret<ShortVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun getInt(index: Int): Int {
        requireIndex(index, Int.SIZE_BYTES)
        val ptr = (bytePointer + index)!!.reinterpret<IntVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun getLong(index: Int): Long {
        requireIndex(index, Long.SIZE_BYTES)
        val ptr = (bytePointer + index)!!.reinterpret<LongVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    // Unchecked fast paths (see ReadBuffer.getUnchecked): caller has validated the range, so skip the
    // per-element requireIndex that K/N can't hoist out of a loop the way a JIT does.
    override fun getUnchecked(index: Int): Byte = bytePointer[index]

    override fun getLongUnchecked(index: Int): Long {
        val ptr = (bytePointer + index)!!.reinterpret<LongVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    // Whole FNV digest in C (raw pointer arithmetic, no per-element CPointer materialization) — via the
    // shared nativeFnv1aHashRange (buf_fnv1a_64). Mirrors the linux NativeBuffer override so both native
    // backends get the same fast path from one place (see ReadBuffer.hashRange default).
    override fun hashRange(
        offset: Int,
        length: Int,
    ): Long {
        requireIndex(offset, length)
        return nativeFnv1aHashRange(
            (bytePointer + offset)!!,
            length,
            bigEndian = byteOrder == ByteOrder.BIG_ENDIAN,
        )
    }

    // Hex transform in C (raw pointer-to-pointer, shuffle-vectorized) when dest is also native — see
    // nativeEncodeHexInto / buf_hex_encode; falls back to the portable common path otherwise. Mirrors
    // the linux NativeBuffer override so both native backends share one fast path.
    override fun encodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        upperCase: Boolean,
    ) {
        requireIndex(offset, length)
        nativeEncodeHexInto(nativeAddress, dest, offset, length, upperCase)
    }

    override fun decodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        requireIndex(offset, length)
        nativeDecodeHexInto(nativeAddress, dest, offset, length)
    }

    // Base64 transform in C when dest is also native — see nativeEncodeBase64Into / buf_base64_encode;
    // falls back to the portable common path otherwise. Mirrors the linux NativeBuffer override.
    override fun encodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        urlSafe: Boolean,
        padded: Boolean,
    ) {
        requireIndex(offset, length)
        nativeEncodeBase64Into(nativeAddress, dest, offset, length, urlSafe, padded)
    }

    override fun decodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        requireIndex(offset, length)
        nativeDecodeBase64Into(nativeAddress, dest, offset, length)
    }

    override fun readShort(): Short {
        requireReadable(2)
        val ptr = (bytePointer + position)!!.reinterpret<ShortVar>()
        val value = ptr[0]
        position += 2
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun readInt(): Int {
        requireReadable(Int.SIZE_BYTES)
        val ptr = (bytePointer + position)!!.reinterpret<IntVar>()
        val value = ptr[0]
        position += Int.SIZE_BYTES
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun readLong(): Long {
        requireReadable(Long.SIZE_BYTES)
        val ptr = (bytePointer + position)!!.reinterpret<LongVar>()
        val value = ptr[0]
        position += Long.SIZE_BYTES
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun slice(byteOrder: ByteOrder): MutableDataBufferSlice {
        // Zero-copy slice using pointer arithmetic
        return MutableDataBufferSlice(this, position, limit - position, byteOrder)
    }

    override fun readByteArray(size: Int): ByteArray {
        if (size < 1) {
            return ByteArray(0)
        }
        requireReadable(size)
        // Direct pointer read to avoid NSData allocation
        val result = (bytePointer + position)!!.readBytes(size)
        position += size
        return result
    }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        if (length == 0) return
        requireReadable(length)
        dst.usePinned { pinned ->
            memcpy(pinned.addressOf(offset), (bytePointer + position)!!, length.convert())
        }
        position += length
    }

    override fun readString(
        length: Int,
        charset: Charset,
    ): String {
        if (length == 0) return ""
        requireReadable(length)
        if (!ownsData) {
            val bytes = (bytePointer + position)!!.readBytes(length)
            position += length
            return bytes.decodeToString()
        }
        val subdata = data.subdataWithRange(NSMakeRange(position.convert(), length.convert()))
        val stringEncoding = charset.toEncoding()

        @Suppress("CAST_NEVER_SUCCEEDS")
        @OptIn(kotlinx.cinterop.BetaInteropApi::class)
        val string =
            NSString.create(subdata, stringEncoding) as String?
                ?: throw CharacterCodingException("Malformed $charset bytes")
        position += length
        return string
    }

    // endregion

    // region Write operations

    override fun resetForWrite() {
        position = 0
        limit = capacity
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        checkWriteBounds(1)
        bytePointer[position++] = byte
        return this
    }

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        checkIndexBounds(index, 1)
        bytePointer[index] = byte
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        checkWriteBounds(2)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) short.reverseBytes() else short
        (bytePointer + position)!!.reinterpret<ShortVar>()[0] = value
        position += 2
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        checkIndexBounds(index, 2)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) short.reverseBytes() else short
        (bytePointer + index)!!.reinterpret<ShortVar>()[0] = value
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        checkWriteBounds(Int.SIZE_BYTES)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) int.reverseBytes() else int
        (bytePointer + position)!!.reinterpret<IntVar>()[0] = value
        position += Int.SIZE_BYTES
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        checkIndexBounds(index, Int.SIZE_BYTES)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) int.reverseBytes() else int
        (bytePointer + index)!!.reinterpret<IntVar>()[0] = value
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        checkWriteBounds(Long.SIZE_BYTES)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) long.reverseBytes() else long
        (bytePointer + position)!!.reinterpret<LongVar>()[0] = value
        position += Long.SIZE_BYTES
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        checkIndexBounds(index, Long.SIZE_BYTES)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) long.reverseBytes() else long
        (bytePointer + index)!!.reinterpret<LongVar>()[0] = value
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        if (length < 1) {
            return this
        }
        checkWriteBounds(length)
        if (ownsData) {
            val range = NSMakeRange(position.convert(), length.convert())
            bytes.usePinned { pin ->
                data.replaceBytesInRange(range, pin.addressOf(offset))
            }
        } else {
            bytes.usePinned { pin ->
                memcpy((bytePointer + position)!!, pin.addressOf(offset), length.convert())
            }
        }
        position += length
        return this
    }

    // memmove, not memcpy: the source may be this buffer or a view of it.
    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) = writeRange(source, sourceOffset, length) { unwrapped ->
        if (unwrapped is NativeMemoryAccess) {
            memmove(
                bytePointer + position,
                (unwrapped.nativeAddress + sourceOffset).toCPointer<ByteVar>(),
                length.convert(),
            )
            position += length
        } else {
            copyRangeByIndex(source, sourceOffset, length)
        }
    }

    override fun write(buffer: ReadBuffer) {
        val bytesToCopy = buffer.remaining()
        if (bytesToCopy == 0) return
        checkWriteBounds(bytesToCopy)
        val srcNative = buffer.nativeMemoryAccess
        if (srcNative != null) {
            val srcPtr = srcNative.nativeAddress.toCPointer<ByteVar>()!! + buffer.position()
            val dstPtr = bytePointer + position
            memcpy(dstPtr, srcPtr, bytesToCopy.convert())
        } else {
            val srcManaged = buffer.managedMemoryAccess
            if (srcManaged != null) {
                srcManaged.backingArray.usePinned { pinned ->
                    val srcPtr = pinned.addressOf(srcManaged.arrayOffset + buffer.position())
                    memcpy(bytePointer + position, srcPtr, bytesToCopy.convert())
                }
            } else {
                writeBytes(buffer.readByteArray(bytesToCopy))
                return // readByteArray already advances buffer position
            }
        }
        position += bytesToCopy
        buffer.position(buffer.position() + bytesToCopy)
    }

    override fun writeString(
        text: CharSequence,
        charset: Charset,
    ): WriteBuffer {
        val stringData = encodeToNSData(text, charset)

        @Suppress("UNCHECKED_CAST")
        val stringBytes = stringData.bytes as CPointer<ByteVar>
        val stringLength = stringData.length.toInt()

        checkWriteBounds(stringLength)
        memcpy(bytePointer + position, stringBytes, stringLength.convert())
        position += stringLength
        return this
    }

    override fun <W> writeText(
        text: CharSequence,
        policy: TextPolicy<W, *>,
    ): W =
        dispatchWriteText(text, policy) { t ->
            // This platform's writeString(UTF8) already substitutes U+FFFD for unpaired
            // surrogates (pinned by TextEncodingTests), so it is the substituting core.
            val start = position()
            writeString(t, Charset.UTF8)
            position() - start
        }

    override fun <D> readText(
        length: Int,
        policy: TextPolicy<*, D>,
    ): D {
        if (policy is CustomTextPolicy) return dispatchReadText(this, length, policy)
        val start = position()
        // Explicit, before any decode or staging: a hostile length must raise the same catchable
        // underflow here as on every other platform, rather than whatever identity the platform
        // decoder happens to surface.
        if (length < 0 || remaining() < length) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read $length byte(s) at position $start " +
                    "(limit=${limit()}, remaining=${remaining()})",
            )
        }
        return try {
            // Foundation decode straight from native memory — probe-verified to reject exactly
            // the ill-formed vector set (typed CharacterCodingException, position unchanged).
            policy.decoded(readString(length, Charset.UTF8))
        } catch (
            @Suppress("SwallowedException") e: CharacterCodingException,
        ) {
            // Rare path: stage once for the reference decoder's canonical answer.
            val bytes = copyToByteArray(length)
            position(start)
            when (policy) {
                Utf8.Lenient -> {
                    val value = Utf8TextDecoder.decodeSubstituting(bytes, 0, length)
                    position(start + length)
                    policy.decoded(value)
                }
                Utf8.Strict, Utf8.Checked ->
                    policy.malformedRead(Utf8TextDecoder.firstMalformedOffset(bytes, 0, length))
                is CustomTextPolicy -> error("unreachable: handled above")
            }
        }
    }

    // endregion

    // region Position/Limit management

    override fun limit(): Int = limit

    override fun position(): Int = position

    override fun position(newPosition: Int) {
        checkPositionBounds(newPosition, limit)
        position = newPosition
    }

    fun close() = Unit

    // endregion

    // region Optimized bulk operations

    /**
     * SIMD-optimized XOR mask using buf_xor_mask (auto-vectorized by clang at -O2).
     */
    override fun xorMask(
        mask: Int,
        maskOffset: Int,
    ) {
        if (mask == 0) return
        val size = limit - position
        if (size == 0) return
        // The mask Int is big-endian (byte 0 = MSB). Native memory is little-endian,
        // so reverseBytes() ensures mask_bytes[0] from memcpy matches the first byte to XOR.
        val nativeMask = mask.reverseBytes().toUInt()
        buf_xor_mask(
            (bytePointer + position)!!.reinterpret(),
            size.convert(),
            nativeMask,
            maskOffset.convert(),
        )
    }

    /**
     * SIMD-optimized fused copy + XOR mask using buf_xor_mask_copy (auto-vectorized by clang at -O2).
     */
    override fun xorMaskCopy(
        source: ReadBuffer,
        mask: Int,
        maskOffset: Int,
    ) {
        val size = source.remaining()
        if (size == 0) return
        if (mask == 0) {
            write(source)
            return
        }

        val nativeMask = mask.reverseBytes().toUInt()
        val srcNative = source.nativeMemoryAccess
        if (srcNative != null) {
            buf_xor_mask_copy(
                (srcNative.nativeAddress.toCPointer<ByteVar>()!! + source.position())!!.reinterpret(),
                (bytePointer + position)!!.reinterpret(),
                size.convert(),
                nativeMask,
                maskOffset.convert(),
            )
        } else {
            val srcManaged = source.managedMemoryAccess
            if (srcManaged != null) {
                srcManaged.backingArray.usePinned { pinned ->
                    buf_xor_mask_copy(
                        pinned.addressOf(srcManaged.arrayOffset + source.position()).reinterpret(),
                        (bytePointer + position)!!.reinterpret(),
                        size.convert(),
                        nativeMask,
                        maskOffset.convert(),
                    )
                }
            } else {
                super.xorMaskCopy(source, mask, maskOffset)
                return
            }
        }
        position += size
        source.position(source.position() + size)
    }

    /**
     * Optimized fill using memset (OS-provided SIMD implementation).
     */
    override fun fill(value: Byte): WriteBuffer {
        val count = remaining()
        if (count == 0) return this
        memset(bytePointer + position, value.toInt(), count.convert())
        position += count
        return this
    }

    // endregion

    // region Optimized comparison operations

    /**
     * Optimized content comparison using memcmp.
     */
    override fun contentEquals(other: ReadBuffer): Boolean {
        if (remaining() != other.remaining()) return false
        val size = remaining()
        if (size == 0) return true

        val otherNative = other.nativeMemoryAccess
        if (otherNative != null) {
            return memcmp(
                bytePointer + position,
                otherNative.nativeAddress.toCPointer<ByteVar>()!! + other.position(),
                size.convert(),
            ) == 0
        }
        val otherManaged = other.managedMemoryAccess
        if (otherManaged != null) {
            return otherManaged.backingArray.usePinned { pinned ->
                memcmp(
                    bytePointer + position,
                    pinned.addressOf(otherManaged.arrayOffset + other.position()),
                    size.convert(),
                ) == 0
            }
        }
        return super.contentEquals(other)
    }

    /**
     * SIMD-optimized mismatch using buf_mismatch (auto-vectorized by clang at -O2).
     */
    override fun mismatch(other: ReadBuffer): Int {
        val thisRemaining = remaining()
        val otherRemaining = other.remaining()
        val minLength = minOf(thisRemaining, otherRemaining)

        if (minLength == 0) {
            return if (thisRemaining != otherRemaining) 0 else -1
        }

        val otherNative = other.nativeMemoryAccess
        val otherManaged = other.managedMemoryAccess
        val result =
            if (otherNative != null) {
                buf_mismatch(
                    (bytePointer + position)!!.reinterpret(),
                    (otherNative.nativeAddress.toCPointer<ByteVar>()!! + other.position())!!.reinterpret(),
                    minLength.convert(),
                ).toInt()
            } else if (otherManaged != null) {
                otherManaged.backingArray.usePinned { pinned ->
                    buf_mismatch(
                        (bytePointer + position)!!.reinterpret(),
                        pinned.addressOf(otherManaged.arrayOffset + other.position())!!.reinterpret(),
                        minLength.convert(),
                    ).toInt()
                }
            } else {
                return super.mismatch(other)
            }

        if (result != -1) return result
        return if (thisRemaining != otherRemaining) minLength else -1
    }

    /**
     * Optimized single byte indexOf using memchr.
     */
    override fun indexOf(byte: Byte): Int {
        val size = remaining()
        if (size == 0) return -1

        val result = memchr(bytePointer + position, byte.toInt(), size.convert())
        return if (result == null) {
            -1
        } else {
            @Suppress("UNCHECKED_CAST")
            ((result as CPointer<ByteVar>).toLong() - (bytePointer + position).toLong()).toInt()
        }
    }

    /**
     * Optimized indexOf(Short) using native C implementation.
     * When [aligned] is true, uses SIMD auto-vectorized aligned scanning.
     */
    override fun indexOf(
        value: Short,
        aligned: Boolean,
    ): Int {
        val size = remaining()
        if (size < 2) return -1
        val nativeValue = if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
        val fn = if (aligned) ::buf_indexof_short_aligned else ::buf_indexof_short
        return fn(
            (bytePointer + position)!!.reinterpret(),
            size.convert(),
            nativeValue.toUShort(),
        ).toInt()
    }

    /**
     * Optimized indexOf(Int) using native C implementation.
     * When [aligned] is true, uses SIMD auto-vectorized aligned scanning.
     */
    override fun indexOf(
        value: Int,
        aligned: Boolean,
    ): Int {
        val size = remaining()
        if (size < Int.SIZE_BYTES) return -1
        val nativeValue = if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
        val fn = if (aligned) ::buf_indexof_int_aligned else ::buf_indexof_int
        return fn(
            (bytePointer + position)!!.reinterpret(),
            size.convert(),
            nativeValue.toUInt(),
        ).toInt()
    }

    /**
     * Optimized indexOf(Long) using native C implementation.
     * When [aligned] is true, uses SIMD auto-vectorized aligned scanning.
     */
    override fun indexOf(
        value: Long,
        aligned: Boolean,
    ): Int {
        val size = remaining()
        if (size < Long.SIZE_BYTES) return -1
        val nativeValue = if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
        val fn = if (aligned) ::buf_indexof_long_aligned else ::buf_indexof_long
        return fn(
            (bytePointer + position)!!.reinterpret(),
            size.convert(),
            nativeValue.toULong(),
        ).toInt()
    }

    // endregion

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)
}

/**
 * Zero-copy slice view of a MutableDataBuffer.
 * Uses pointer arithmetic instead of subdataWithRange to avoid NSData allocation.
 */
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, UnsafeNumber::class)
class MutableDataBufferSlice(
    private val parent: MutableDataBuffer,
    private val sliceOffset: Int,
    private val sliceLength: Int,
    override val byteOrder: ByteOrder = parent.byteOrder,
) : PlatformBuffer,
    NativeMemoryAccess {
    override val capacity: Int get() = sliceLength
    private var position: Int = 0
    private var limit: Int = sliceLength

    // Pointer to the start of this slice's data (uses parent's cached pointer, not NSMutableData)
    val bytePointer: CPointer<ByteVar> = (parent.nativeAddress.toCPointer<ByteVar>()!! + sliceOffset)!!

    override val nativeAddress: Long get() = bytePointer.toLong()

    override val nativeSize: Long get() = sliceLength.toLong()

    override fun resetForRead() {
        limit = position
        position = 0
    }

    override fun setLimit(limit: Int) {
        checkLimitBounds(limit, capacity)
        this.limit = limit
        if (position > limit) position = limit
    }

    private fun requireReadable(needed: Int) {
        if (position + needed > limit) {
            throw BufferUnderflowException(
                "read of $needed byte(s) at position $position exceeds limit $limit",
            )
        }
    }

    private fun requireIndex(
        index: Int,
        needed: Int,
    ) {
        if (index < 0 || index + needed > limit) {
            throw BufferUnderflowException(
                "absolute read of $needed byte(s) at index $index exceeds limit $limit",
            )
        }
    }

    override fun readByte(): Byte {
        requireReadable(1)
        return bytePointer[position++]
    }

    override fun get(index: Int): Byte {
        requireIndex(index, 1)
        return bytePointer[index]
    }

    override fun getShort(index: Int): Short {
        requireIndex(index, 2)
        val ptr = (bytePointer + index)!!.reinterpret<ShortVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun getInt(index: Int): Int {
        requireIndex(index, Int.SIZE_BYTES)
        val ptr = (bytePointer + index)!!.reinterpret<IntVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun getLong(index: Int): Long {
        requireIndex(index, Long.SIZE_BYTES)
        val ptr = (bytePointer + index)!!.reinterpret<LongVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    // Unchecked fast paths (see ReadBuffer.getUnchecked): caller has validated the range, so skip the
    // per-element requireIndex that K/N can't hoist out of a loop the way a JIT does.
    override fun getUnchecked(index: Int): Byte = bytePointer[index]

    override fun getLongUnchecked(index: Int): Long {
        val ptr = (bytePointer + index)!!.reinterpret<LongVar>()
        val value = ptr[0]
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    // Whole FNV digest in C (raw pointer arithmetic, no per-element CPointer materialization) — via the
    // shared nativeFnv1aHashRange (buf_fnv1a_64). Mirrors the linux NativeBuffer override so both native
    // backends get the same fast path from one place (see ReadBuffer.hashRange default).
    override fun hashRange(
        offset: Int,
        length: Int,
    ): Long {
        requireIndex(offset, length)
        return nativeFnv1aHashRange(
            (bytePointer + offset)!!,
            length,
            bigEndian = byteOrder == ByteOrder.BIG_ENDIAN,
        )
    }

    // Hex transform in C (raw pointer-to-pointer, shuffle-vectorized) when dest is also native — see
    // nativeEncodeHexInto / buf_hex_encode; falls back to the portable common path otherwise. Mirrors
    // the linux NativeBuffer override so both native backends share one fast path.
    override fun encodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        upperCase: Boolean,
    ) {
        requireIndex(offset, length)
        nativeEncodeHexInto(nativeAddress, dest, offset, length, upperCase)
    }

    override fun decodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        requireIndex(offset, length)
        nativeDecodeHexInto(nativeAddress, dest, offset, length)
    }

    // Base64 transform in C when dest is also native — see nativeEncodeBase64Into / buf_base64_encode;
    // falls back to the portable common path otherwise. Mirrors the linux NativeBuffer override.
    override fun encodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        urlSafe: Boolean,
        padded: Boolean,
    ) {
        requireIndex(offset, length)
        nativeEncodeBase64Into(nativeAddress, dest, offset, length, urlSafe, padded)
    }

    override fun decodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        requireIndex(offset, length)
        nativeDecodeBase64Into(nativeAddress, dest, offset, length)
    }

    override fun readShort(): Short {
        requireReadable(2)
        val ptr = (bytePointer + position)!!.reinterpret<ShortVar>()
        val value = ptr[0]
        position += 2
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun readInt(): Int {
        requireReadable(Int.SIZE_BYTES)
        val ptr = (bytePointer + position)!!.reinterpret<IntVar>()
        val value = ptr[0]
        position += Int.SIZE_BYTES
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun readLong(): Long {
        requireReadable(Long.SIZE_BYTES)
        val ptr = (bytePointer + position)!!.reinterpret<LongVar>()
        val value = ptr[0]
        position += Long.SIZE_BYTES
        return if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value
    }

    override fun slice(byteOrder: ByteOrder): MutableDataBufferSlice =
        MutableDataBufferSlice(parent, sliceOffset + position, limit - position, byteOrder)

    override fun readByteArray(size: Int): ByteArray {
        if (size < 1) {
            return ByteArray(0)
        }
        requireReadable(size)
        val result = (bytePointer + position)!!.readBytes(size)
        position += size
        return result
    }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        if (length == 0) return
        requireReadable(length)
        dst.usePinned { pinned ->
            memcpy(pinned.addressOf(offset), (bytePointer + position)!!, length.convert())
        }
        position += length
    }

    override fun readString(
        length: Int,
        charset: Charset,
    ): String {
        if (length == 0) return ""
        requireReadable(length)
        val parentData = parent.data
        if (!parent.ownsData) {
            // External pointer: no NSData available, use byte decoding
            val bytes = (bytePointer + position)!!.readBytes(length)
            position += length
            return bytes.decodeToString()
        }
        val subdata =
            parentData.subdataWithRange(
                NSMakeRange((sliceOffset + position).convert(), length.convert()),
            )
        val stringEncoding = charset.toEncoding()

        @Suppress("CAST_NEVER_SUCCEEDS")
        @OptIn(kotlinx.cinterop.BetaInteropApi::class)
        val string =
            NSString.create(subdata, stringEncoding) as String?
                ?: throw CharacterCodingException("Malformed $charset bytes")
        position += length
        return string
    }

    override fun limit(): Int = limit

    override fun position(): Int = position

    override fun position(newPosition: Int) {
        checkPositionBounds(newPosition, limit)
        position = newPosition
    }

    /**
     * Optimized single byte indexOf using memchr.
     */
    override fun indexOf(byte: Byte): Int {
        val size = remaining()
        if (size == 0) return -1

        val result = memchr(bytePointer + position, byte.toInt(), size.convert())
        return if (result == null) {
            -1
        } else {
            @Suppress("UNCHECKED_CAST")
            ((result as CPointer<ByteVar>).toLong() - (bytePointer + position).toLong()).toInt()
        }
    }

    // region Write operations — slice writes propagate to parent's NSMutableData
    // because bytePointer aliases parent.bytePointer + sliceOffset.

    override fun resetForWrite() {
        position = 0
        limit = sliceLength
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        checkWriteBounds(1)
        bytePointer[position++] = byte
        return this
    }

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        checkIndexBounds(index, 1)
        bytePointer[index] = byte
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        checkIndexBounds(index, 2)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) short.reverseBytes() else short
        (bytePointer + index)!!.reinterpret<ShortVar>()[0] = value
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        checkIndexBounds(index, Int.SIZE_BYTES)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) int.reverseBytes() else int
        (bytePointer + index)!!.reinterpret<IntVar>()[0] = value
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        checkIndexBounds(index, Long.SIZE_BYTES)
        val value = if (byteOrder == ByteOrder.BIG_ENDIAN) long.reverseBytes() else long
        (bytePointer + index)!!.reinterpret<LongVar>()[0] = value
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        if (length < 1) return this
        checkWriteBounds(length)
        bytes.usePinned { pin ->
            memcpy((bytePointer + position)!!, pin.addressOf(offset), length.convert())
        }
        position += length
        return this
    }

    // memmove, not memcpy: the source may be this buffer or a view of it.
    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) = writeRange(source, sourceOffset, length) { unwrapped ->
        if (unwrapped is NativeMemoryAccess) {
            memmove(
                bytePointer + position,
                (unwrapped.nativeAddress + sourceOffset).toCPointer<ByteVar>(),
                length.convert(),
            )
            position += length
        } else {
            copyRangeByIndex(source, sourceOffset, length)
        }
    }

    override fun write(buffer: ReadBuffer) {
        val bytesToCopy = buffer.remaining()
        if (bytesToCopy == 0) return
        checkWriteBounds(bytesToCopy)
        val srcNative = buffer.nativeMemoryAccess
        if (srcNative != null) {
            val srcPtr = srcNative.nativeAddress.toCPointer<ByteVar>()!! + buffer.position()
            memcpy(bytePointer + position, srcPtr, bytesToCopy.convert())
        } else {
            val srcManaged = buffer.managedMemoryAccess
            if (srcManaged != null) {
                srcManaged.backingArray.usePinned { pinned ->
                    memcpy(
                        bytePointer + position,
                        pinned.addressOf(srcManaged.arrayOffset + buffer.position()),
                        bytesToCopy.convert(),
                    )
                }
            } else {
                writeBytes(buffer.readByteArray(bytesToCopy))
                return
            }
        }
        position += bytesToCopy
        buffer.position(buffer.position() + bytesToCopy)
    }

    override fun writeString(
        text: CharSequence,
        charset: Charset,
    ): WriteBuffer {
        val stringData = encodeToNSData(text, charset)

        @Suppress("UNCHECKED_CAST")
        val stringBytes = stringData.bytes as CPointer<ByteVar>
        val stringLength = stringData.length.toInt()

        checkWriteBounds(stringLength)
        memcpy(bytePointer + position, stringBytes, stringLength.convert())
        position += stringLength
        return this
    }

    override fun <W> writeText(
        text: CharSequence,
        policy: TextPolicy<W, *>,
    ): W =
        dispatchWriteText(text, policy) { t ->
            // This platform's writeString(UTF8) already substitutes U+FFFD for unpaired
            // surrogates (pinned by TextEncodingTests), so it is the substituting core.
            val start = position()
            writeString(t, Charset.UTF8)
            position() - start
        }

    override fun <D> readText(
        length: Int,
        policy: TextPolicy<*, D>,
    ): D {
        if (policy is CustomTextPolicy) return dispatchReadText(this, length, policy)
        val start = position()
        // Explicit, before any decode or staging: a hostile length must raise the same catchable
        // underflow here as on every other platform, rather than whatever identity the platform
        // decoder happens to surface.
        if (length < 0 || remaining() < length) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read $length byte(s) at position $start " +
                    "(limit=${limit()}, remaining=${remaining()})",
            )
        }
        return try {
            // Foundation decode straight from native memory — probe-verified to reject exactly
            // the ill-formed vector set (typed CharacterCodingException, position unchanged).
            policy.decoded(readString(length, Charset.UTF8))
        } catch (
            @Suppress("SwallowedException") e: CharacterCodingException,
        ) {
            // Rare path: stage once for the reference decoder's canonical answer.
            val bytes = copyToByteArray(length)
            position(start)
            when (policy) {
                Utf8.Lenient -> {
                    val value = Utf8TextDecoder.decodeSubstituting(bytes, 0, length)
                    position(start + length)
                    policy.decoded(value)
                }
                Utf8.Strict, Utf8.Checked ->
                    policy.malformedRead(Utf8TextDecoder.firstMalformedOffset(bytes, 0, length))
                is CustomTextPolicy -> error("unreachable: handled above")
            }
        }
    }

    fun close() = Unit

    // endregion

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)
}
