package com.ditchoom.buffer.text

import com.ditchoom.buffer.Charset

// Linux supports UTF-8 only (the same limit NativeBuffer had); UTF-8 itself is read and written by `buffer`.

internal actual fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String =
    when (charset) {
        Charset.UTF8 -> bytes.decodeToString(offset, offset + length, throwOnInvalidSequence = true)
        else -> throw UnsupportedOperationException("Linux platforms only support UTF-8 charset. Got: $charset")
    }

internal actual fun encodeText(
    text: CharSequence,
    charset: Charset,
): ByteArray =
    when (charset) {
        Charset.UTF8 -> text.toString().encodeToByteArray()
        else -> throw UnsupportedOperationException("Linux platforms only support UTF-8 charset. Got: $charset")
    }
