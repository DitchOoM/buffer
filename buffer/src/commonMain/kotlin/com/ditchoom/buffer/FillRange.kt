@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

/**
 * The shared body of [WriteBuffer.fill] (range): checks `[index, index + length)` as a whole inside `[0, limit())`,
 * then fills it by absolute writes and moves no position. A buffer with a backing array fills with one array fill;
 * any other buffer writes eight bytes at a time, then the tail.
 */
internal fun WriteBuffer.fillRange(
    index: Int,
    length: Int,
    value: Byte,
) {
    if (!rangeFits(index, length, limit())) {
        throw BufferOverflowException(
            "Buffer overflow: cannot fill $length byte(s) at index $index (limit=${limit()})",
        )
    }
    if (length == 0) return
    val managed = managedMemoryAccess
    if (managed != null) {
        val start = managed.arrayOffset + index
        managed.backingArray.fill(value, start, start + length)
        return
    }
    val word = (value.toLong() and BufferConstants.BYTE_MASK.toLong()) * BufferConstants.BYTE_BROADCAST
    var at = index
    val end = index + length
    while (end - at >= Long.SIZE_BYTES) {
        set(at, word)
        at += Long.SIZE_BYTES
    }
    while (at < end) {
        set(at, value)
        at++
    }
}
