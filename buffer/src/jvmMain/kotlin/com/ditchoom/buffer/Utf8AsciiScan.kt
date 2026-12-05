package com.ditchoom.buffer

// JDK 8-10. Shadowed on JDK 11+ by jvm11Main/Utf8AsciiScan.kt (multi-release JAR).
internal actual object Utf8AsciiScan {
    actual fun prefix(
        array: ByteArray,
        offset: Int,
        length: Int,
    ): Int = asciiPrefixByBytes(array, offset, length)
}
