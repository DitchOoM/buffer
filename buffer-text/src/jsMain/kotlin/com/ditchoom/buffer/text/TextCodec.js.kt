package com.ditchoom.buffer.text

import com.ditchoom.buffer.Charset
import org.khronos.webgl.Int8Array

internal actual fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String {
    val encoding =
        when (charset) {
            Charset.UTF8 -> "utf-8"
            Charset.UTF16BigEndian -> "utf-16be"
            Charset.UTF16LittleEndian -> "utf-16le"
            Charset.ASCII -> "ascii"
            Charset.ISOLatin1 -> "iso-8859-1"
            Charset.UTF16,
            Charset.UTF32,
            Charset.UTF32LittleEndian,
            Charset.UTF32BigEndian,
            -> throw UnsupportedOperationException("Not sure how to implement")
        }
    // ByteArray on Kotlin/JS is an Int8Array at runtime: view the window without copying.
    val view = bytes.unsafeCast<Int8Array>().subarray(offset, offset + length)
    val decoder = js("new TextDecoder(encoding, { fatal: true })")
    return decoder.decode(view).unsafeCast<String>()
}

internal actual fun encodeText(
    text: CharSequence,
    charset: Charset,
): ByteArray =
    when (charset) {
        Charset.UTF8 -> text.toString().encodeToByteArray()
        else -> throw UnsupportedOperationException("Unable to encode in $charset. Must use Charset.UTF8")
    }
