package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Copies `src[srcIndex, srcIndex + length)` to `dst[dstIndex, dstIndex + length)` by absolute index,
 * moving neither buffer's position and allocating nothing. JDK 21+ (multi-release JAR) uses the bulk
 * absolute `ByteBuffer.put(int, ByteBuffer, int, int)`; JDK 17-20 and Android copy eight bytes at a
 * time up to 32 B and use one bulk put through a duplicate above that ([copyByteBufferRangeByLongs]).
 * Bounds are the caller's to check.
 */
internal expect fun copyByteBufferRange(
    src: BaseJvmBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
)

/**
 * Copies `src[srcIndex, srcIndex + length)` into `dst[dstIndex, ...)` by absolute index, moving no position. JDK 21+
 * (multi-release JAR) uses the bulk absolute `ByteBuffer.get(int, byte[], int, int)` and allocates nothing; JDK 17-20 and Android
 * read a byte at a time up to 16 B and use one bulk get through a duplicate above that ([copyByteBufferRangeToArrayBulk]).
 * Bounds are the caller's to check.
 */
internal expect fun copyByteBufferRangeToArray(
    src: BaseJvmBuffer,
    srcIndex: Int,
    dst: ByteArray,
    dstIndex: Int,
    length: Int,
)
