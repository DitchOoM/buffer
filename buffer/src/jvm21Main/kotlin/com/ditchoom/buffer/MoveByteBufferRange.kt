@file:Suppress("unused") // Loaded at runtime via multi-release JAR, not referenced directly

package com.ditchoom.buffer

import java.nio.ByteBuffer

// JDK 16+ bulk absolute put within one buffer: documented to behave as if the source were first copied to an
// intermediate location when source and destination share memory, i.e. memmove. One intrinsic copy.
internal fun moveByteBufferRange(
    buffer: ByteBuffer,
    from: Int,
    to: Int,
    length: Int,
) {
    buffer.put(to, buffer, from, length)
}
