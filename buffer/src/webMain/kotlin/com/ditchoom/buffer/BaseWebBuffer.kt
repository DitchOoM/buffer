package com.ditchoom.buffer

/**
 * Base class for web platform buffers (JS and WASM).
 * Contains shared position/limit management and delegates memory access to subclasses.
 */
abstract class BaseWebBuffer(
    final override val capacity: Int,
    final override val byteOrder: ByteOrder,
) : PlatformBuffer {
    protected var positionValue: Int = 0
    protected var limitValue: Int = capacity
    protected val littleEndian: Boolean = byteOrder == ByteOrder.LITTLE_ENDIAN

    // Abstract methods - platform specific memory access
    // All subclasses must implement these for optimal performance
    protected abstract fun loadByte(index: Int): Byte

    protected abstract fun loadShort(index: Int): Short

    protected abstract fun loadInt(index: Int): Int

    protected abstract fun loadLong(index: Int): Long

    protected abstract fun storeByte(
        index: Int,
        value: Byte,
    )

    protected abstract fun storeShort(
        index: Int,
        value: Short,
    )

    protected abstract fun storeInt(
        index: Int,
        value: Int,
    )

    protected abstract fun storeLong(
        index: Int,
        value: Long,
    )

    // Position/Limit management - shared implementation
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

    protected fun requireReadable(needed: Int) {
        if (positionValue + needed > limitValue) {
            throw BufferUnderflowException(
                "read of $needed byte(s) at position $positionValue exceeds limit $limitValue",
            )
        }
    }

    protected fun requireIndex(
        index: Int,
        needed: Int,
    ) {
        if (index < 0 || index + needed > limitValue) {
            throw BufferUnderflowException(
                "absolute read of $needed byte(s) at index $index exceeds limit $limitValue",
            )
        }
    }

    // ReadBuffer implementation using abstract load methods
    override fun readByte(): Byte {
        requireReadable(1)
        val value = loadByte(positionValue)
        positionValue++
        return value
    }

    override fun get(index: Int): Byte {
        requireIndex(index, 1)
        return loadByte(index)
    }

    // Unchecked fast paths (see ReadBuffer.getUnchecked): the caller (a bulk primitive) has validated
    // the whole range, so skip the per-element requireIndex that JS/WASM can't hoist out of a loop.
    override fun getUnchecked(index: Int): Byte = loadByte(index)

    override fun getLongUnchecked(index: Int): Long = loadLong(index)

    override fun readShort(): Short {
        requireReadable(Short.SIZE_BYTES)
        val value = loadShort(positionValue)
        positionValue += Short.SIZE_BYTES
        return value
    }

    override fun getShort(index: Int): Short {
        requireIndex(index, Short.SIZE_BYTES)
        return loadShort(index)
    }

    override fun readInt(): Int {
        requireReadable(Int.SIZE_BYTES)
        val value = loadInt(positionValue)
        positionValue += Int.SIZE_BYTES
        return value
    }

    override fun getInt(index: Int): Int {
        requireIndex(index, Int.SIZE_BYTES)
        return loadInt(index)
    }

    override fun readLong(): Long {
        requireReadable(Long.SIZE_BYTES)
        val value = loadLong(positionValue)
        positionValue += Long.SIZE_BYTES
        return value
    }

    override fun getLong(index: Int): Long {
        requireIndex(index, Long.SIZE_BYTES)
        return loadLong(index)
    }

    // WriteBuffer implementation using abstract store methods
    override fun writeByte(byte: Byte): WriteBuffer {
        checkWriteBounds(1)
        storeByte(positionValue, byte)
        positionValue++
        return this
    }

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        checkIndexBounds(index, 1)
        storeByte(index, byte)
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        checkWriteBounds(Short.SIZE_BYTES)
        storeShort(positionValue, short)
        positionValue += Short.SIZE_BYTES
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        checkIndexBounds(index, Short.SIZE_BYTES)
        storeShort(index, short)
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        checkWriteBounds(Int.SIZE_BYTES)
        storeInt(positionValue, int)
        positionValue += Int.SIZE_BYTES
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        checkIndexBounds(index, Int.SIZE_BYTES)
        storeInt(index, int)
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        checkWriteBounds(Long.SIZE_BYTES)
        storeLong(positionValue, long)
        positionValue += Long.SIZE_BYTES
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        checkIndexBounds(index, Long.SIZE_BYTES)
        storeLong(index, long)
        return this
    }

    fun close() {
        // Default no-op, can be overridden if cleanup is needed
    }
}
