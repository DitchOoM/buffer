package com.ditchoom.buffer

import java.nio.ByteBuffer

/** The eight-bytes-at-a-time body of [copyByteBufferRange] for runtimes without the bulk absolute put. */
internal fun copyByteBufferRangeByLongs(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
) {
    // getLong/putLong each apply their own buffer's order; a mismatch would swap every word.
    val swap = src.order() != dst.order()
    var copied = 0
    while (length - copied >= Long.SIZE_BYTES) {
        val word = src.getLong(srcIndex + copied)
        dst.putLong(dstIndex + copied, if (swap) java.lang.Long.reverseBytes(word) else word)
        copied += Long.SIZE_BYTES
    }
    while (copied < length) {
        dst.put(dstIndex + copied, src.get(srcIndex + copied))
        copied++
    }
}
