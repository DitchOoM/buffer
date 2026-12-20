package com.ditchoom.buffer

import java.nio.ByteBuffer

// JDK 8-10 / Android. Shadowed on JDK 11+ by jvm11Main/Utf8HeapValidate.kt (multi-release JAR).
internal actual object Utf8HeapValidate {
    actual fun validate(
        buffer: ByteBuffer,
        offset: Int,
        length: Int,
        from: Utf8Progress.Valid,
    ): Utf8Progress = validateHeapByteBuffer(buffer, offset, length, from)
}
