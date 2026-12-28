package com.ditchoom.buffer

internal actual object Utf8AsciiScan {
    actual fun prefix(
        array: ByteArray,
        offset: Int,
        length: Int,
    ): Int = asciiPrefixByBytes(array, offset, length)
}
