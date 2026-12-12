package com.ditchoom.buffer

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
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSMakeRange
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.subdataWithRange
import platform.posix.memchr
import platform.posix.memcmp
import platform.posix.memcpy

/**
 * Read-only buffer backed by NSData (Apple native memory).
 *
 * This buffer provides zero-copy read access to NSData. It does not copy the
 * underlying data, making it efficient for reading large data from Apple APIs.
 *
 * For mutable buffers, use [MutableDataBuffer] instead.
 *
 * @property data The underlying NSData instance (read-only).
 */
@Suppress("UNCHECKED_CAST")
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class, UnsafeNumber::class)
class NSDataBuffer(
    val data: NSData,
    override val byteOrder: ByteOrder,
) : ReadBuffer,
    NativeMemoryAccess {
    private var position: Int = 0
    private var limit: Int = data.length.toInt()
    val capacity: Int = data.length.toInt()

    @Suppress("UNCHECKED_CAST")
    private val bytePointer: CPointer<ByteVar> = data.bytes as CPointer<ByteVar>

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

    override fun slice(byteOrder: ByteOrder): ReadBuffer {
        // Zero-copy slice using pointer arithmetic
        return NSDataBufferSlice(this, position, limit - position, byteOrder)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): ReadBuffer {
        checkAbsoluteReadRange(offset, length)
        return NSDataBufferSlice(this, offset, length, byteOrder)
    }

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
        // memcpy from NSData-backed native memory into the pinned ByteArray.
        dst.usePinned { pinned ->
            memcpy(pinned.addressOf(offset), (bytePointer + position)!!, length.convert())
        }
        position += length
    }

    internal fun readUtf8String(length: Int): String {
        if (length == 0) return ""
        requireReadable(length)
        val subdata =
            data.subdataWithRange(
                NSMakeRange(position.convert(), length.convert()),
            )
        val stringEncoding = NSUTF8StringEncoding
        val string =
            NSString.create(subdata, stringEncoding)?.toString()
                ?: throw IllegalArgumentException("Failed to decode bytes as UTF-8")
        position += length
        return string
    }

    // endregion

    // region Position/Limit management

    override fun remaining(): Int = limit - position

    override fun hasRemaining(): Boolean = position < limit

    override fun position(): Int = position

    override fun position(newPosition: Int) {
        checkPositionBounds(newPosition, limit)
        position = newPosition
    }

    override fun limit(): Int = limit

    // endregion

    // region Optimized comparison using memcmp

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

    // endregion

    // region Optimized indexOf using memchr

    override fun indexOf(byte: Byte): Int {
        val searchPtr = bytePointer + position
        val result = memchr(searchPtr, byte.toInt(), remaining().convert())
        return if (result != null) {
            (result.toLong() - searchPtr!!.toLong()).toInt()
        } else {
            -1
        }
    }

    // endregion

    fun close() {
        // NSData is reference-counted by ARC, no explicit cleanup needed
    }

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)

    override fun toString() = "NSDataBuffer[pos=$position lim=$limit cap=$capacity]"
}

/**
 * Zero-copy slice of an NSDataBuffer.
 * Uses pointer arithmetic to reference a portion of the parent buffer's memory.
 */
@Suppress("UNCHECKED_CAST")
@OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class, UnsafeNumber::class)
internal class NSDataBufferSlice(
    private val parent: NSDataBuffer,
    private val sliceOffset: Int,
    val capacity: Int,
    override val byteOrder: ByteOrder = parent.byteOrder,
) : ReadBuffer,
    NativeMemoryAccess {
    private var position: Int = 0
    private var limit: Int = capacity

    // Pointer to the start of this slice's data
    val bytePointer: CPointer<ByteVar> = (parent.data.bytes as CPointer<ByteVar> + sliceOffset)!!

    override val nativeAddress: Long get() = bytePointer.toLong()

    override val nativeSize: Long get() = capacity.toLong()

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

    // ktlint (no .editorconfig) collapses this expression body onto one line, so it cannot be wrapped.
    @Suppress("MaxLineLength")
    override fun slice(byteOrder: ByteOrder): ReadBuffer = NSDataBufferSlice(parent, sliceOffset + position, limit - position, byteOrder)

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): ReadBuffer {
        checkAbsoluteReadRange(offset, length)
        return NSDataBufferSlice(parent, sliceOffset + offset, length, byteOrder)
    }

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

    internal fun readUtf8String(length: Int): String {
        if (length == 0) return ""
        requireReadable(length)
        val subdata =
            parent.data.subdataWithRange(
                NSMakeRange((sliceOffset + position).convert(), length.convert()),
            )
        val stringEncoding = NSUTF8StringEncoding
        val string =
            NSString.create(subdata, stringEncoding)?.toString()
                ?: throw IllegalArgumentException("Failed to decode bytes as UTF-8")
        position += length
        return string
    }

    override fun remaining(): Int = limit - position

    override fun hasRemaining(): Boolean = position < limit

    override fun position(): Int = position

    override fun position(newPosition: Int) {
        checkPositionBounds(newPosition, limit)
        position = newPosition
    }

    override fun limit(): Int = limit

    override fun indexOf(byte: Byte): Int {
        val searchPtr = bytePointer + position
        val result = memchr(searchPtr, byte.toInt(), remaining().convert())
        return if (result != null) {
            (result.toLong() - searchPtr!!.toLong()).toInt()
        } else {
            -1
        }
    }

    fun close() {
        // No cleanup needed
    }

    override fun toString() = "NSDataBufferSlice[pos=$position lim=$limit cap=$capacity offset=$sliceOffset]"
}
