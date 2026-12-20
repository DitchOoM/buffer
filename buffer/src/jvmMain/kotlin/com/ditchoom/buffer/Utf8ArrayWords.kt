package com.ditchoom.buffer

// JDK 8-10 / Android. Shadowed on JDK 11+ by jvm11Main/Utf8ArrayWords.kt (multi-release JAR).
internal actual object Utf8ArrayWords {
    actual val AVAILABLE: Boolean = false

    actual fun word(
        array: ByteArray,
        index: Int,
    ): Long = throw UnsupportedOperationException("no byte-array view before JDK 11")
}
