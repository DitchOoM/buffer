@file:Suppress("unused") // Loaded at runtime via multi-release JAR, not referenced directly

package com.ditchoom.buffer

import java.nio.ByteBuffer

// JDK 16+ bulk absolute put (shadows the eight-bytes-at-a-time version in jvmMain via the
// multi-release JAR): one intrinsic copy, neither position moves, nothing allocated.
internal fun copyByteBufferRange(
    src: BaseJvmBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
) {
    dst.put(dstIndex, src.byteBuffer, srcIndex, length)
}

// JDK 13+ bulk absolute get (shadows the byte-at-a-time version in jvmMain via the multi-release JAR).
internal fun copyByteBufferRangeToArray(
    src: BaseJvmBuffer,
    srcIndex: Int,
    dst: ByteArray,
    dstIndex: Int,
    length: Int,
) {
    src.byteBuffer.get(srcIndex, dst, dstIndex, length)
}
