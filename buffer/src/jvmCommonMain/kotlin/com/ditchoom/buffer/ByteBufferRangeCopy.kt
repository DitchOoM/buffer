package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Copies `src[srcIndex, srcIndex + length)` to `dst[dstIndex, dstIndex + length)` by absolute index,
 * moving neither buffer's position and allocating nothing. JDK 21+ (multi-release JAR) uses the bulk
 * absolute `ByteBuffer.put(int, ByteBuffer, int, int)`; JDK 8-20 and Android copy eight bytes at a
 * time ([copyByteBufferRangeByLongs]). Bounds are the caller's to check.
 */
internal expect fun copyByteBufferRange(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
)

/**
 * Copies `src[srcIndex, srcIndex + length)` into `dst[dstIndex, ...)` by absolute index, moving no position and allocating
 * nothing. JDK 13+ (multi-release JAR) uses the bulk absolute `ByteBuffer.get(int, byte[], int, int)`; JDK 8-12 and Android
 * read a byte at a time. Bounds are the caller's to check.
 */
internal expect fun copyByteBufferRangeToArray(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteArray,
    dstIndex: Int,
    length: Int,
)
