package com.ditchoom.buffer.text

import com.ditchoom.buffer.CharacterDecodingException
import com.ditchoom.buffer.Charset

private const val ASCII_MAX = 0x7F
private const val BYTE_MASK_LINUX = 0xFF
private const val HEX_RADIX = 16
private const val BYTE_BITS = 8
private const val HIGH_SURROGATE_FIRST = 0xD800
private const val HIGH_SURROGATE_LAST = 0xDBFF
private const val LOW_SURROGATE_FIRST = 0xDC00
private const val LOW_SURROGATE_LAST = 0xDFFF
private const val REPLACEMENT = '�'

/**
 * Linux/Native implementation of string decoding: UTF-8 through Kotlin's strict decoder, ISO-8859-1 and US-ASCII as a
 * byte-to-char map (a byte above 0x7F is an error in ASCII), and UTF-16 big/little-endian with one U+FFFD per
 * ill-formed unit (WHATWG / Unicode 3.9). UTF-16 with a byte order mark and UTF-32 are not offered.
 */
internal actual fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String {
    val endIndex = offset + length
    return when (charset) {
        Charset.UTF8 -> bytes.decodeToString(offset, endIndex, throwOnInvalidSequence = true)
        Charset.ISOLatin1 -> singleByteString(bytes, offset, endIndex, latin1 = true)
        Charset.ASCII -> singleByteString(bytes, offset, endIndex, latin1 = false)
        Charset.UTF16BigEndian -> utf16String(bytes, offset, endIndex, bigEndian = true)
        Charset.UTF16LittleEndian -> utf16String(bytes, offset, endIndex, bigEndian = false)
        else ->
            throw UnsupportedOperationException(
                "Linux platforms support UTF-8, ASCII, ISO-8859-1 and UTF-16 BE/LE. Got: $charset",
            )
    }
}

private fun singleByteString(
    data: ByteArray,
    startIndex: Int,
    endIndex: Int,
    latin1: Boolean,
): String {
    val chars = CharArray(endIndex - startIndex)
    for (i in chars.indices) {
        val b = data[startIndex + i].toInt() and BYTE_MASK_LINUX
        if (!latin1 && b > ASCII_MAX) {
            throw CharacterDecodingException("byte 0x${b.toString(HEX_RADIX)} at offset $i is not US-ASCII", i)
        }
        chars[i] = b.toChar()
    }
    return chars.concatToString()
}

private fun utf16String(
    data: ByteArray,
    startIndex: Int,
    endIndex: Int,
    bigEndian: Boolean,
): String {
    val units = (endIndex - startIndex) / 2
    val out = StringBuilder(units + 1)
    var i = 0

    fun unit(at: Int): Int {
        val a = data[startIndex + at * 2].toInt() and BYTE_MASK_LINUX
        val b = data[startIndex + at * 2 + 1].toInt() and BYTE_MASK_LINUX
        return if (bigEndian) (a shl BYTE_BITS) or b else (b shl BYTE_BITS) or a
    }
    while (i < units) {
        val u = unit(i)
        i++
        when {
            u in HIGH_SURROGATE_FIRST..HIGH_SURROGATE_LAST ->
                if (i < units && unit(i) in LOW_SURROGATE_FIRST..LOW_SURROGATE_LAST) {
                    out.append(u.toChar()).append(unit(i).toChar())
                    i++
                } else {
                    out.append(REPLACEMENT)
                }
            u in LOW_SURROGATE_FIRST..LOW_SURROGATE_LAST -> out.append(REPLACEMENT)
            else -> out.append(u.toChar())
        }
    }
    if ((endIndex - startIndex) % 2 != 0) out.append(REPLACEMENT)
    return out.toString()
}

internal actual fun encodeText(
    text: CharSequence,
    charset: Charset,
): ByteArray =
    when (charset) {
        Charset.UTF8 -> text.toString().encodeToByteArray()
        else -> throw UnsupportedOperationException("Linux platforms only support UTF-8 charset. Got: $charset")
    }
