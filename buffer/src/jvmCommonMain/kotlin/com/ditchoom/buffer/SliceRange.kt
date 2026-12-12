package com.ditchoom.buffer

import java.nio.Buffer
import java.nio.ByteBuffer

/**
 * A view of `[offset, offset + length)` of this ByteBuffer by absolute index, made through a
 * [ByteBuffer.duplicate] so this buffer's own position and limit are never touched, not even
 * transiently. Works on every JDK and on Android (`ByteBuffer.slice(int, int)` needs JDK 13 / API 34).
 * The result has big-endian order and position 0, like [ByteBuffer.slice]; callers set the order.
 */
internal fun ByteBuffer.sliceRange(
    offset: Int,
    length: Int,
): ByteBuffer {
    val view = duplicate() as Buffer
    // Limit first: the duplicate's limit may sit below `offset`, and position may not exceed it.
    view.limit(offset + length)
    view.position(offset)
    return (view as ByteBuffer).slice()
}
