@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.UnsafeNumber::class)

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
import com.ditchoom.buffer.cinterop.simdutf.buf_simdutf_convert_utf16le_to_utf8
import com.ditchoom.buffer.cinterop.simdutf.buf_simdutf_convert_utf8_to_chararray
import com.ditchoom.buffer.cinterop.simdutf.buf_simdutf_utf16_length_from_utf8
import com.ditchoom.buffer.cinterop.simdutf.buf_simdutf_utf8_length_from_utf16le
import com.ditchoom.buffer.cinterop.simdutf.buf_simdutf_validate_utf8
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ShortVar
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.plus
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kotlinx.cinterop.usePinned
import platform.posix.free
import platform.posix.malloc
import platform.posix.memchr
import platform.posix.memcmp
import platform.posix.memmove
import platform.posix.memset

/**
 * Buffer implementation using native memory (malloc/free) on Linux.
 *
 * Provides true zero-copy access for io_uring and other native I/O operations.
 * Memory is allocated outside Kotlin/Native GC heap - no pinning required.
 *
 * IMPORTANT: Must be explicitly closed to free native memory.
 *
 * Usage with io_uring:
 * ```kotlin
 * val buffer = NativeBuffer.allocate(65536)
 * val ptr = buffer.nativeAddress.toCPointer<ByteVar>()!!
 * io_uring_prep_recv(sqe, sockfd, ptr, buffer.capacity, 0)
 * // ... after read completes ...
 * buffer.position(bytesRead)
 * buffer.resetForRead()
 * return buffer // caller is responsible for closing
 * ```
 */
@Suppress("DEPRECATION")
class NativeBuffer private constructor(
    private val ptr: CPointer<ByteVar>,
    override val capacity: Int,
    override val byteOrder: ByteOrder,
    private val ownsMemory: Boolean = true,
) : PlatformBuffer,
    NativeMemoryAccess,
    CloseableBuffer {
    private var positionValue: Int = 0
    private var limitValue: Int = capacity
    private var closed: Boolean = false

    // Cache the raw pointer once: ptr is immutable, so ptr.toLong() is constant. Recomputing it per
    // multi-byte access showed up as ~19% (cinterop <get-rawValue>) in native hot-loop profiles, since
    // every getShort/getInt/getLong reads through nativeAddress. The byte path keeps using ptr[index]
    // directly (the UnsafeMemory.getByte alternative measured slower).
    private val baseAddress: Long = ptr.toLong()

    override val nativeAddress: Long get() = baseAddress
    override val nativeSize: Long get() = capacity.toLong()

    private val littleEndian = byteOrder == ByteOrder.LITTLE_ENDIAN

    // All current Kotlin/Native targets (ARM64, x86_64) are little-endian.
    // This would need updating if a big-endian target (e.g. s390x) is ever added.
    private val nativeIsLittleEndian = true

    companion object {
        fun allocate(
            size: Int,
            byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
        ): NativeBuffer {
            val ptr =
                malloc(size.convert())?.reinterpret<ByteVar>()
                    ?: throw OutOfMemoryError("Failed to allocate $size bytes")
            return NativeBuffer(ptr, size, byteOrder)
        }

        /**
         * Wraps an externally-owned native address as a [NativeBuffer] without taking ownership.
         * The caller is responsible for the memory lifetime — [freeNativeMemory] will NOT call free().
         */
        fun wrapExternal(
            address: Long,
            size: Int,
            byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
        ): NativeBuffer {
            val ptr =
                address.toCPointer<ByteVar>()
                    ?: throw IllegalArgumentException("Cannot wrap null address (0)")
            return NativeBuffer(ptr, size, byteOrder, ownsMemory = false)
        }
    }

    private fun checkOpen() = check(!closed) { "Buffer closed" }

    override fun position(): Int = positionValue

    override fun position(newPosition: Int) {
        checkPositionBounds(newPosition, limitValue)
        positionValue = newPosition
    }

    override fun limit(): Int = limitValue

    override fun setLimit(limit: Int) {
        checkLimitBounds(limit, capacity)
        limitValue = limit
    }

    override fun resetForRead() {
        limitValue = positionValue
        positionValue = 0
    }

    override fun resetForWrite() {
        positionValue = 0
        limitValue = capacity
    }

    // === Read operations ===

    private fun requireReadable(needed: Int) {
        if (positionValue + needed > limitValue) {
            throw BufferUnderflowException(
                "read of $needed byte(s) at position $positionValue exceeds limit $limitValue",
            )
        }
    }

    private fun requireIndex(
        index: Int,
        needed: Int,
    ) {
        if (index < 0 || index + needed > limitValue) {
            throw BufferUnderflowException(
                "absolute read of $needed byte(s) at index $index exceeds limit $limitValue",
            )
        }
    }

    override fun readByte(): Byte {
        checkOpen()
        requireReadable(1)
        return ptr[positionValue++]
    }

    override fun get(index: Int): Byte {
        checkOpen()
        requireIndex(index, 1)
        return ptr[index]
    }

    override fun readShort(): Short {
        checkOpen()
        requireReadable(2)
        val raw = UnsafeMemory.getShort(nativeAddress + positionValue)
        positionValue += 2
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun getShort(index: Int): Short {
        checkOpen()
        requireIndex(index, 2)
        val raw = UnsafeMemory.getShort(nativeAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun readInt(): Int {
        checkOpen()
        requireReadable(Int.SIZE_BYTES)
        val raw = UnsafeMemory.getInt(nativeAddress + positionValue)
        positionValue += Int.SIZE_BYTES
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun getInt(index: Int): Int {
        checkOpen()
        requireIndex(index, Int.SIZE_BYTES)
        val raw = UnsafeMemory.getInt(nativeAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun readLong(): Long {
        checkOpen()
        requireReadable(Long.SIZE_BYTES)
        val raw = UnsafeMemory.getLong(nativeAddress + positionValue)
        positionValue += Long.SIZE_BYTES
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun getLong(index: Int): Long {
        checkOpen()
        requireIndex(index, Long.SIZE_BYTES)
        val raw = UnsafeMemory.getLong(nativeAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    // Unchecked fast paths (see ReadBuffer.getUnchecked): the caller (a bulk primitive) has already
    // validated the whole range, so skip the per-element checkOpen()/requireIndex() that K/N can't
    // hoist out of the loop the way a JIT does. ~27% of native 1BRC time was these per-element checks.
    override fun getUnchecked(index: Int): Byte = ptr[index]

    override fun getLongUnchecked(index: Int): Long {
        val raw = UnsafeMemory.getLong(nativeAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    // Whole FNV digest in C (one pointer materialization, raw arithmetic in the loop) — see buf_fnv1a_64.
    override fun hashRange(
        offset: Int,
        length: Int,
    ): Long {
        checkOpen()
        requireIndex(offset, length)
        return nativeFnv1aHashRange(
            (baseAddress + offset).toCPointer<ByteVar>()!!,
            length,
            bigEndian = !littleEndian,
        )
    }

    // Hex transform in C (raw pointer-to-pointer, shuffle-vectorized) when dest is also native — see
    // nativeEncodeHexInto / buf_hex_encode; falls back to the portable common path otherwise.
    override fun encodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        upperCase: Boolean,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeEncodeHexInto(baseAddress, dest, offset, length, upperCase)
    }

    override fun decodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeDecodeHexInto(baseAddress, dest, offset, length)
    }

    // Base64 transform in C when dest is also native — see nativeEncodeBase64Into / buf_base64_encode;
    // falls back to the portable common path otherwise.
    override fun encodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        urlSafe: Boolean,
        padded: Boolean,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeEncodeBase64Into(baseAddress, dest, offset, length, urlSafe, padded)
    }

    override fun decodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeDecodeBase64Into(baseAddress, dest, offset, length)
    }

    override fun readByteArray(size: Int): ByteArray {
        checkOpen()
        if (size < 1) return ByteArray(0)
        requireReadable(size)
        val array = ByteArray(size)
        UnsafeMemory.copyMemoryToArray(nativeAddress + positionValue, array, 0, size)
        positionValue += size
        return array
    }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        checkOpen()
        if (length == 0) return
        requireReadable(length)
        UnsafeMemory.copyMemoryToArray(nativeAddress + positionValue, dst, offset, length)
        positionValue += length
    }

    override fun readString(
        length: Int,
        charset: Charset,
    ): String {
        checkOpen()
        if (charset != Charset.UTF8) {
            throw UnsupportedOperationException("NativeBuffer only supports UTF-8 charset. Got: $charset")
        }
        if (length == 0) return ""
        requireReadable(length)
        val result = simdutfDecodeUtf8((ptr + positionValue)!!, length)
        positionValue += length
        return result
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        checkOpen()
        val sliceAddress = nativeAddress + positionValue
        return NativeBufferSlice(sliceAddress, remaining(), byteOrder, this)
    }

    // === Write operations ===

    override fun writeByte(byte: Byte): WriteBuffer {
        checkOpen()
        checkWriteBounds(1)
        ptr[positionValue++] = byte
        return this
    }

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, 1)
        ptr[index] = byte
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        checkOpen()
        checkWriteBounds(2)
        set(positionValue, short)
        positionValue += 2
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, 2)
        val value = if (littleEndian == nativeIsLittleEndian) short else short.reverseBytes()
        UnsafeMemory.putShort(nativeAddress + index, value)
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        checkOpen()
        checkWriteBounds(Int.SIZE_BYTES)
        set(positionValue, int)
        positionValue += Int.SIZE_BYTES
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, Int.SIZE_BYTES)
        val value = if (littleEndian == nativeIsLittleEndian) int else int.reverseBytes()
        UnsafeMemory.putInt(nativeAddress + index, value)
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        checkOpen()
        checkWriteBounds(Long.SIZE_BYTES)
        set(positionValue, long)
        positionValue += Long.SIZE_BYTES
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, Long.SIZE_BYTES)
        val value = if (littleEndian == nativeIsLittleEndian) long else long.reverseBytes()
        UnsafeMemory.putLong(nativeAddress + index, value)
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        checkOpen()
        checkWriteBounds(length)
        UnsafeMemory.copyMemoryFromArray(bytes, offset, nativeAddress + positionValue, length)
        positionValue += length
        return this
    }

    // memmove, not memcpy: the source may be this buffer or a view of it.
    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) {
        checkOpen()
        writeRange(source, sourceOffset, length) { unwrapped ->
            if (unwrapped is NativeMemoryAccess) {
                memmove(
                    (nativeAddress + positionValue).toCPointer<ByteVar>(),
                    (unwrapped.nativeAddress + sourceOffset).toCPointer<ByteVar>(),
                    length.convert(),
                )
                positionValue += length
            } else {
                copyRangeByIndex(source, sourceOffset, length)
            }
        }
    }

    override fun write(buffer: ReadBuffer) {
        checkOpen()
        val size = buffer.remaining()
        if (size == 0) return
        checkWriteBounds(size)

        // Zero-copy path: check if source has native memory access
        val srcNative = buffer.nativeMemoryAccess
        if (srcNative != null) {
            UnsafeMemory.copyMemory(
                srcNative.nativeAddress + buffer.position(),
                nativeAddress + positionValue,
                size.toLong(),
            )
            positionValue += size
            buffer.position(buffer.position() + size)
            return
        }

        // Zero-copy path: check if source has managed array access
        val srcManaged = buffer.managedMemoryAccess
        if (srcManaged != null) {
            UnsafeMemory.copyMemoryFromArray(
                srcManaged.backingArray,
                srcManaged.arrayOffset + buffer.position(),
                nativeAddress + positionValue,
                size,
            )
            positionValue += size
            buffer.position(buffer.position() + size)
            return
        }

        // Fallback: copy via temporary array
        writeBytes(buffer.readByteArray(size))
    }

    override fun writeString(
        text: CharSequence,
        charset: Charset,
    ): WriteBuffer {
        checkOpen()
        if (charset != Charset.UTF8) {
            throw UnsupportedOperationException("NativeBuffer only supports UTF-8 charset. Got: $charset")
        }
        val str = text.toString()
        val len = str.length
        if (len == 0) return this
        // Pin the chars once and let simdutf do both jobs from the same pointer: measure the
        // encoded UTF-8 byte length, then transcode. This replaces the former str.utf8Length()
        // Kotlin char loop (CharSequence#get virtual dispatch + Int boxing), which walked the
        // string a second time purely for the bounds check.
        val chars = str.toCharArray()
        val dstAddr = nativeAddress + positionValue
        val written =
            chars.usePinned { pinned ->
                val src = pinned.addressOf(0)
                // simdutf writes the full multi-byte output with no destination-capacity cap, so the
                // bound must be checked against the actual encoded byte count, not the char count.
                // Checking only `len` (the ASCII minimum) would let a multi-byte string overrun.
                checkWriteBounds(buf_simdutf_utf8_length_from_utf16le(src.reinterpret(), len.convert()).toInt())
                buf_simdutf_convert_utf16le_to_utf8(
                    src.reinterpret(),
                    len.convert(),
                    dstAddr.toCPointer()!!,
                ).toInt()
            }
        positionValue += written
        return this
    }

    override fun <W> writeText(
        text: CharSequence,
        policy: TextPolicy<W, *>,
    ): W =
        dispatchWriteText(text, policy) { t ->
            // simdutf transcodes well-formed text in one pass but whole-write no-ops on any
            // unpaired surrogate (position unchanged). The rare ill-formed case falls back to
            // the common substituting encoder so the U+FFFD byte contract still holds.
            val start = position()
            writeString(t, Charset.UTF8)
            if (position() == start && t.isNotEmpty()) {
                writeBytes(Utf8TextEncoder.encodeSubstituting(t))
            }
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
            // simdutf decode straight from native memory — probe-verified to reject exactly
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

    // === Optimized bulk operations ===

    /**
     * SIMD-optimized XOR mask using buf_xor_mask.
     */
    override fun xorMask(
        mask: Int,
        maskOffset: Int,
    ) {
        checkOpen()
        if (mask == 0) return
        val size = remaining()
        if (size == 0) return
        // The mask Int is big-endian (byte 0 = MSB). Native memory is little-endian,
        // so reverseBytes() ensures mask_bytes[0] from memcpy matches the first byte to XOR.
        val nativeMask = mask.reverseBytes().toUInt()
        buf_xor_mask(
            (ptr + positionValue)!!.reinterpret<UByteVar>(),
            size.convert(),
            nativeMask,
            maskOffset.toULong(),
        )
    }

    /**
     * SIMD-optimized fused copy + XOR mask using buf_xor_mask_copy.
     */
    override fun xorMaskCopy(
        source: ReadBuffer,
        mask: Int,
        maskOffset: Int,
    ) {
        checkOpen()
        val size = source.remaining()
        if (size == 0) return
        if (mask == 0) {
            write(source)
            return
        }

        val srcNative = source.nativeMemoryAccess
        if (srcNative != null) {
            val nativeMask = mask.reverseBytes().toUInt()
            buf_xor_mask_copy(
                (srcNative.nativeAddress + source.position()).toCPointer<UByteVar>(),
                (ptr + positionValue)!!.reinterpret<UByteVar>(),
                size.convert(),
                nativeMask,
                maskOffset.toULong(),
            )
            positionValue += size
            source.position(source.position() + size)
            return
        }

        // Fallback: use default byte-at-a-time implementation
        super.xorMaskCopy(source, mask, maskOffset)
    }

    /**
     * Optimized fill using memset.
     */
    override fun fill(value: Byte): WriteBuffer {
        checkOpen()
        val count = remaining()
        if (count == 0) return this
        memset(ptr + positionValue, value.toInt(), count.convert())
        positionValue += count
        return this
    }

    /**
     * Optimized contentEquals using memcmp.
     */
    override fun contentEquals(other: ReadBuffer): Boolean {
        checkOpen()
        if (remaining() != other.remaining()) return false
        val size = remaining()
        if (size == 0) return true

        val otherNative = other.nativeMemoryAccess
        if (otherNative != null) {
            return memcmp(
                ptr + positionValue,
                otherNative.nativeAddress.toCPointer<ByteVar>()!! + other.position(),
                size.convert(),
            ) == 0
        }
        val otherManaged = other.managedMemoryAccess
        if (otherManaged != null) {
            return otherManaged.backingArray.usePinned { pinned ->
                memcmp(
                    ptr + positionValue,
                    pinned.addressOf(otherManaged.arrayOffset + other.position()),
                    size.convert(),
                ) == 0
            }
        }
        return super.contentEquals(other)
    }

    /**
     * SIMD-optimized mismatch using buf_mismatch.
     */
    override fun mismatch(other: ReadBuffer): Int {
        checkOpen()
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
                    (ptr + positionValue)!!.reinterpret(),
                    (otherNative.nativeAddress.toCPointer<ByteVar>()!! + other.position())!!.reinterpret(),
                    minLength.convert(),
                ).toInt()
            } else if (otherManaged != null) {
                otherManaged.backingArray.usePinned { pinned ->
                    buf_mismatch(
                        (ptr + positionValue)!!.reinterpret(),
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
     * Optimized indexOf(Byte) using memchr.
     */
    override fun indexOf(byte: Byte): Int {
        checkOpen()
        val size = remaining()
        if (size == 0) return -1

        val result = memchr(ptr + positionValue, byte.toInt(), size.convert())
        return if (result == null) {
            -1
        } else {
            @Suppress("UNCHECKED_CAST")
            ((result as CPointer<ByteVar>).toLong() - (ptr + positionValue).toLong()).toInt()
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
        checkOpen()
        val size = remaining()
        if (size < 2) return -1
        val nativeValue = if (littleEndian == nativeIsLittleEndian) value else value.reverseBytes()
        val fn = if (aligned) ::buf_indexof_short_aligned else ::buf_indexof_short
        return fn(
            (ptr + positionValue)!!.reinterpret(),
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
        checkOpen()
        val size = remaining()
        if (size < Int.SIZE_BYTES) return -1
        val nativeValue = if (littleEndian == nativeIsLittleEndian) value else value.reverseBytes()
        val fn = if (aligned) ::buf_indexof_int_aligned else ::buf_indexof_int
        return fn(
            (ptr + positionValue)!!.reinterpret(),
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
        checkOpen()
        val size = remaining()
        if (size < Long.SIZE_BYTES) return -1
        val nativeValue = if (littleEndian == nativeIsLittleEndian) value else value.reverseBytes()
        val fn = if (aligned) ::buf_indexof_long_aligned else ::buf_indexof_long
        return fn(
            (ptr + positionValue)!!.reinterpret(),
            size.convert(),
            nativeValue.toULong(),
        ).toInt()
    }

    override val isFreed: Boolean get() = closed

    override fun freeNativeMemory() {
        if (!closed) {
            closed = true
            if (ownsMemory) {
                free(ptr)
            }
        }
    }

    fun close() = freeNativeMemory()

    fun isClosed(): Boolean = closed

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)

    override fun toString() = "NativeBuffer[pos=${position()} lim=${limit()} cap=$capacity]"
}

/**
 * Slice of a NativeBuffer sharing parent's memory. Writes propagate to
 * the parent's buffer because [baseAddress] aliases parent.nativeAddress
 * + sliceOffset.
 */
private class NativeBufferSlice(
    private val baseAddress: Long,
    override val capacity: Int,
    override val byteOrder: ByteOrder,
    private val parent: NativeBuffer,
) : PlatformBuffer,
    NativeMemoryAccess {
    private var positionValue: Int = 0
    private var limitValue: Int = capacity

    override val nativeAddress: Long get() = baseAddress
    override val nativeSize: Long get() = capacity.toLong()

    private val littleEndian = byteOrder == ByteOrder.LITTLE_ENDIAN

    // All current Kotlin/Native targets (ARM64, x86_64) are little-endian.
    // This would need updating if a big-endian target (e.g. s390x) is ever added.
    private val nativeIsLittleEndian = true

    private fun checkOpen() = check(!parent.isClosed()) { "Parent buffer closed" }

    override fun position(): Int = positionValue

    override fun position(newPosition: Int) {
        checkPositionBounds(newPosition, limitValue)
        positionValue = newPosition
    }

    override fun limit(): Int = limitValue

    override fun setLimit(limit: Int) {
        checkLimitBounds(limit, capacity)
        limitValue = limit
    }

    override fun resetForRead() {
        limitValue = positionValue
        positionValue = 0
    }

    private fun requireReadable(needed: Int) {
        if (positionValue + needed > limitValue) {
            throw BufferUnderflowException(
                "read of $needed byte(s) at position $positionValue exceeds limit $limitValue",
            )
        }
    }

    private fun requireIndex(
        index: Int,
        needed: Int,
    ) {
        if (index < 0 || index + needed > limitValue) {
            throw BufferUnderflowException(
                "absolute read of $needed byte(s) at index $index exceeds limit $limitValue",
            )
        }
    }

    override fun readByte(): Byte {
        checkOpen()
        requireReadable(1)
        return UnsafeMemory.getByte(baseAddress + positionValue++)
    }

    override fun get(index: Int): Byte {
        checkOpen()
        requireIndex(index, 1)
        return UnsafeMemory.getByte(baseAddress + index)
    }

    override fun readShort(): Short {
        checkOpen()
        requireReadable(2)
        val raw = UnsafeMemory.getShort(baseAddress + positionValue)
        positionValue += 2
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun getShort(index: Int): Short {
        checkOpen()
        requireIndex(index, 2)
        val raw = UnsafeMemory.getShort(baseAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun readInt(): Int {
        checkOpen()
        requireReadable(Int.SIZE_BYTES)
        val raw = UnsafeMemory.getInt(baseAddress + positionValue)
        positionValue += Int.SIZE_BYTES
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun getInt(index: Int): Int {
        checkOpen()
        requireIndex(index, Int.SIZE_BYTES)
        val raw = UnsafeMemory.getInt(baseAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun readLong(): Long {
        checkOpen()
        requireReadable(Long.SIZE_BYTES)
        val raw = UnsafeMemory.getLong(baseAddress + positionValue)
        positionValue += Long.SIZE_BYTES
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    override fun getLong(index: Int): Long {
        checkOpen()
        requireIndex(index, Long.SIZE_BYTES)
        val raw = UnsafeMemory.getLong(baseAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    // Unchecked fast paths — see the matching overrides on NativeBuffer and ReadBuffer.getUnchecked.
    override fun getUnchecked(index: Int): Byte = UnsafeMemory.getByte(baseAddress + index)

    override fun getLongUnchecked(index: Int): Long {
        val raw = UnsafeMemory.getLong(baseAddress + index)
        return if (littleEndian == nativeIsLittleEndian) raw else raw.reverseBytes()
    }

    // Whole FNV digest in C — see buf_fnv1a_64 and the matching override on NativeBuffer.
    override fun hashRange(
        offset: Int,
        length: Int,
    ): Long {
        checkOpen()
        requireIndex(offset, length)
        return nativeFnv1aHashRange(
            (baseAddress + offset).toCPointer<ByteVar>()!!,
            length,
            bigEndian = !littleEndian,
        )
    }

    // Hex transform in C — see nativeEncodeHexInto and the matching override on NativeBuffer.
    override fun encodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        upperCase: Boolean,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeEncodeHexInto(baseAddress, dest, offset, length, upperCase)
    }

    override fun decodeHexInto(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeDecodeHexInto(baseAddress, dest, offset, length)
    }

    // Base64 transform in C when dest is also native — see nativeEncodeBase64Into / buf_base64_encode;
    // falls back to the portable common path otherwise.
    override fun encodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
        urlSafe: Boolean,
        padded: Boolean,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeEncodeBase64Into(baseAddress, dest, offset, length, urlSafe, padded)
    }

    override fun decodeBase64Into(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        checkOpen()
        requireIndex(offset, length)
        nativeDecodeBase64Into(baseAddress, dest, offset, length)
    }

    override fun readByteArray(size: Int): ByteArray {
        checkOpen()
        if (size < 1) return ByteArray(0)
        requireReadable(size)
        val array = ByteArray(size)
        UnsafeMemory.copyMemoryToArray(baseAddress + positionValue, array, 0, size)
        positionValue += size
        return array
    }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        checkOpen()
        if (length == 0) return
        requireReadable(length)
        UnsafeMemory.copyMemoryToArray(baseAddress + positionValue, dst, offset, length)
        positionValue += length
    }

    override fun readString(
        length: Int,
        charset: Charset,
    ): String {
        checkOpen()
        if (charset != Charset.UTF8) {
            throw UnsupportedOperationException("NativeBuffer only supports UTF-8 charset. Got: $charset")
        }
        if (length == 0) return ""
        requireReadable(length)
        val ptr = (baseAddress + positionValue).toCPointer<ByteVar>()!!
        val result = simdutfDecodeUtf8(ptr, length)
        positionValue += length
        return result
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        checkOpen()
        return NativeBufferSlice(baseAddress + positionValue, remaining(), byteOrder, parent)
    }

    // === Write operations — slice writes propagate to parent's malloc'd memory
    // because baseAddress aliases parent.nativeAddress + sliceOffset. ===

    override fun resetForWrite() {
        positionValue = 0
        limitValue = capacity
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        checkOpen()
        checkWriteBounds(1)
        UnsafeMemory.putByte(baseAddress + positionValue++, byte)
        return this
    }

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, 1)
        UnsafeMemory.putByte(baseAddress + index, byte)
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, 2)
        val value = if (littleEndian == nativeIsLittleEndian) short else short.reverseBytes()
        UnsafeMemory.putShort(baseAddress + index, value)
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, Int.SIZE_BYTES)
        val value = if (littleEndian == nativeIsLittleEndian) int else int.reverseBytes()
        UnsafeMemory.putInt(baseAddress + index, value)
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        checkOpen()
        checkIndexBounds(index, Long.SIZE_BYTES)
        val value = if (littleEndian == nativeIsLittleEndian) long else long.reverseBytes()
        UnsafeMemory.putLong(baseAddress + index, value)
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        checkOpen()
        checkWriteBounds(length)
        UnsafeMemory.copyMemoryFromArray(bytes, offset, baseAddress + positionValue, length)
        positionValue += length
        return this
    }

    // memmove, not memcpy: the source may be this buffer or a view of it.
    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) {
        checkOpen()
        writeRange(source, sourceOffset, length) { unwrapped ->
            if (unwrapped is NativeMemoryAccess) {
                memmove(
                    (baseAddress + positionValue).toCPointer<ByteVar>(),
                    (unwrapped.nativeAddress + sourceOffset).toCPointer<ByteVar>(),
                    length.convert(),
                )
                positionValue += length
            } else {
                copyRangeByIndex(source, sourceOffset, length)
            }
        }
    }

    override fun write(buffer: ReadBuffer) {
        checkOpen()
        val size = buffer.remaining()
        if (size == 0) return
        checkWriteBounds(size)

        val srcNative = buffer.nativeMemoryAccess
        if (srcNative != null) {
            UnsafeMemory.copyMemory(
                srcNative.nativeAddress + buffer.position(),
                baseAddress + positionValue,
                size.toLong(),
            )
            positionValue += size
            buffer.position(buffer.position() + size)
            return
        }

        val srcManaged = buffer.managedMemoryAccess
        if (srcManaged != null) {
            UnsafeMemory.copyMemoryFromArray(
                srcManaged.backingArray,
                srcManaged.arrayOffset + buffer.position(),
                baseAddress + positionValue,
                size,
            )
            positionValue += size
            buffer.position(buffer.position() + size)
            return
        }

        writeBytes(buffer.readByteArray(size))
    }

    override fun writeString(
        text: CharSequence,
        charset: Charset,
    ): WriteBuffer {
        checkOpen()
        if (charset != Charset.UTF8) {
            throw UnsupportedOperationException("NativeBuffer slice only supports UTF-8 charset. Got: $charset")
        }
        val str = text.toString()
        val len = str.length
        if (len == 0) return this
        // Pin the chars once and let simdutf both measure the encoded UTF-8 byte length and
        // transcode from the same pointer, replacing the former str.utf8Length() char loop.
        val chars = str.toCharArray()
        val dstAddr = baseAddress + positionValue
        val written =
            chars.usePinned { pinned ->
                val src = pinned.addressOf(0)
                // simdutf writes the full multi-byte output with no destination-capacity cap, so the
                // bound must be checked against the actual encoded byte count, not the char count.
                checkWriteBounds(buf_simdutf_utf8_length_from_utf16le(src.reinterpret(), len.convert()).toInt())
                buf_simdutf_convert_utf16le_to_utf8(
                    src.reinterpret(),
                    len.convert(),
                    dstAddr.toCPointer()!!,
                ).toInt()
            }
        positionValue += written
        return this
    }

    override fun <W> writeText(
        text: CharSequence,
        policy: TextPolicy<W, *>,
    ): W =
        dispatchWriteText(text, policy) { t ->
            // simdutf transcodes well-formed text in one pass but whole-write no-ops on any
            // unpaired surrogate (position unchanged). The rare ill-formed case falls back to
            // the common substituting encoder so the U+FFFD byte contract still holds.
            val start = position()
            writeString(t, Charset.UTF8)
            if (position() == start && t.isNotEmpty()) {
                writeBytes(Utf8TextEncoder.encodeSubstituting(t))
            }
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
            // simdutf decode straight from native memory — probe-verified to reject exactly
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

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)

    override fun toString() = "NativeBufferSlice[pos=$positionValue lim=$limitValue cap=$capacity]"
}

/**
 * Decodes UTF-8 bytes from a native pointer to a String using simdutf SIMD acceleration.
 * Zero-copy from native memory: ptr -> CharArray -> String (no intermediate ByteArray).
 */
private fun simdutfDecodeUtf8(
    ptr: CPointer<ByteVar>,
    length: Int,
): String {
    if (length == 0) return ""
    // Validate UTF-8 before conversion -- simdutf silently replaces invalid sequences.
    // CharacterCodingException matches what ByteArrayBuffer (managed) throws on this platform;
    // this was IllegalArgumentException, making the failure type factory-dependent.
    if (buf_simdutf_validate_utf8(ptr, length.convert()) == 0) {
        throw CharacterCodingException("Malformed UTF-8 bytes")
    }
    val utf16Len = buf_simdutf_utf16_length_from_utf8(ptr, length.convert()).toInt()
    if (utf16Len == 0) return ""
    val charArray = CharArray(utf16Len)
    val written =
        charArray.usePinned { pinned ->
            buf_simdutf_convert_utf8_to_chararray(
                ptr,
                length.convert(),
                pinned.addressOf(0).reinterpret<ShortVar>(),
            ).toInt()
        }
    return if (written > 0) charArray.concatToString(0, written) else ""
}
