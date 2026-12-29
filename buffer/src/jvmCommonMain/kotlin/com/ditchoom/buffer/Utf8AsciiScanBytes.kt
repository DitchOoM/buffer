package com.ditchoom.buffer

/** [Utf8AsciiScan.prefix] by byte reads: OR-ing 32-byte blocks, then the exact byte. */
internal fun asciiPrefixByBytes(
    array: ByteArray,
    offset: Int,
    length: Int,
): Int {
    var i = 0
    while (i + ASCII_BLOCK <= length) {
        var bits = 0
        for (k in offset + i until offset + i + ASCII_BLOCK) bits = bits or array[k].toInt()
        if (bits < 0) break
        i += ASCII_BLOCK
    }
    while (i < length && array[offset + i] >= 0) i++
    return i
}

private const val ASCII_BLOCK = 32
