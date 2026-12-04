package com.ditchoom.buffer

interface PositionBuffer {
    val byteOrder: ByteOrder

    /**
     * @throws IllegalArgumentException if [limit] is negative; the limit is unchanged.
     * @throws BufferOverflowException if [limit] is past the capacity; the limit is unchanged.
     */
    fun setLimit(limit: Int)

    fun limit(): Int

    fun position(): Int

    /**
     * @throws IllegalArgumentException if [newPosition] is negative; the position is unchanged.
     * @throws BufferOverflowException if [newPosition] is past [limit]; the position is unchanged.
     */
    fun position(newPosition: Int)

    fun remaining() = limit() - position()

    fun hasRemaining() = position() < limit()
}
