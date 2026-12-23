package com.ditchoom.buffer

import java.nio.ByteBuffer

// Every JVM/Android buffer is a BaseJvmBuffer, which moves through its ByteBuffer (see moveWithinByteBuffer);
// the common by-address path is never the JVM's.
internal actual fun moveNativeMemory(
    srcAddress: Long,
    dstAddress: Long,
    size: Int,
): Boolean = false

/**
 * `memmove` of `[from, from + length)` to `[to, ...)` inside one ByteBuffer by absolute index, moving no position and
 * allocating nothing. A heap buffer is one `System.arraycopy`; any other goes through [moveByteBufferRange]
 * (JDK 16+: the bulk absolute put, documented to copy "as if through an intermediate location" when source and
 * destination share memory; JDK 17-20 and Android: eight-byte words in the safe direction). No address is needed,
 * so ART's array-less direct buffers (where `ByteBuffer.compact()` throws) and JVMs without `--add-opens` work.
 */
internal fun moveWithinByteBuffer(
    buffer: ByteBuffer,
    from: Int,
    to: Int,
    length: Int,
) {
    if (length == 0 || from == to) return
    if (buffer.hasArray()) {
        val base = buffer.arrayOffset()
        System.arraycopy(buffer.array(), base + from, buffer.array(), base + to, length)
    } else {
        moveByteBufferRange(buffer, from, to, length)
    }
}

/** The [moveByteBufferRange] body for runtimes without the bulk absolute put: words, in the direction the overlap allows. */
internal fun moveByteBufferRangeByLongs(
    buffer: ByteBuffer,
    from: Int,
    to: Int,
    length: Int,
) {
    // Same buffer, same order: no swap. Reads stay ahead of writes going down, behind them going up.
    if (to < from) {
        var done = 0
        while (length - done >= Long.SIZE_BYTES) {
            buffer.putLong(to + done, buffer.getLong(from + done))
            done += Long.SIZE_BYTES
        }
        // per-byte: the last seven bytes, too few for a word
        while (done < length) {
            buffer.put(to + done, buffer.get(from + done))
            done++
        }
    } else {
        var left = length
        while (left >= Long.SIZE_BYTES) {
            left -= Long.SIZE_BYTES
            buffer.putLong(to + left, buffer.getLong(from + left))
        }
        // per-byte: the last seven bytes, too few for a word
        while (left > 0) {
            left--
            buffer.put(to + left, buffer.get(from + left))
        }
    }
}

internal expect fun moveByteBufferRange(
    buffer: ByteBuffer,
    from: Int,
    to: Int,
    length: Int,
)
