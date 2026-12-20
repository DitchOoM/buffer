package com.ditchoom.buffer

import java.nio.ByteBuffer

internal actual fun copyByteBufferRange(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
) {
    // Two direct buffers on a runtime that can read their addresses: one memmove, not eight bytes at a time.
    val from = directAddressOrZero(src)
    val to = if (from != 0L) directAddressOrZero(dst) else 0L
    if (to != 0L) {
        UnsafeMemory.copyMemory(from + srcIndex, to + dstIndex, length.toLong())
    } else {
        copyByteBufferRangeByLongs(src, srcIndex, dst, dstIndex, length)
    }
}

internal actual fun copyByteBufferRangeToArray(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteArray,
    dstIndex: Int,
    length: Int,
) {
    val from = directAddressOrZero(src)
    if (from != 0L) {
        UnsafeMemory.copyMemoryToArray(from + srcIndex, dst, dstIndex, length)
    } else {
        for (i in 0 until length) dst[dstIndex + i] = src.get(srcIndex + i)
    }
}
