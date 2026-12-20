package com.ditchoom.buffer

import java.nio.ByteBuffer

internal actual fun copyByteBufferRange(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
) = copyByteBufferRangeByLongs(src, srcIndex, dst, dstIndex, length)

internal actual fun copyByteBufferRangeToArray(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteArray,
    dstIndex: Int,
    length: Int,
) {
    for (i in 0 until length) dst[dstIndex + i] = src.get(srcIndex + i)
}
