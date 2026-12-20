package com.ditchoom.buffer

import java.nio.ByteBuffer

internal actual fun copyByteBufferRange(
    src: BaseJvmBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
) = copyByteBufferRangeByLongs(src, srcIndex, dst, dstIndex, length)

internal actual fun copyByteBufferRangeToArray(
    src: BaseJvmBuffer,
    srcIndex: Int,
    dst: ByteArray,
    dstIndex: Int,
    length: Int,
) = copyByteBufferRangeToArrayBulk(src, srcIndex, dst, dstIndex, length)
