package com.ditchoom.buffer.text

import com.ditchoom.buffer.CharacterDecodingException
import com.ditchoom.buffer.Charset
import org.khronos.webgl.Int8Array

private const val ASCII_MAX = 0x7F
private const val BYTE_MASK = 0xFF
private const val HEX_RADIX = 16

// One decoder per encoding, made on first use: constructing a TextDecoder costs more than decoding a short string. A
// nullable field, not `by lazy`: on Kotlin/JS the lazy delegate costs several times a short decode (measured).
// ignoreBOM: a decoder that returns text must keep a leading U+FEFF; it is a character (RFC 3629 s6).
private var utf8DecoderOrNull: dynamic = null
private var utf16beDecoderOrNull: dynamic = null
private var utf16leDecoderOrNull: dynamic = null

private fun utf8Decoder(): dynamic {
    var d = utf8DecoderOrNull
    if (d == null) {
        d = js("new TextDecoder('utf-8', { fatal: true, ignoreBOM: true })")
        utf8DecoderOrNull = d
    }
    return d
}

private fun utf16beDecoder(): dynamic {
    var d = utf16beDecoderOrNull
    if (d == null) {
        d = js("new TextDecoder('utf-16be', { fatal: true, ignoreBOM: true })")
        utf16beDecoderOrNull = d
    }
    return d
}

private fun utf16leDecoder(): dynamic {
    var d = utf16leDecoderOrNull
    if (d == null) {
        d = js("new TextDecoder('utf-16le', { fatal: true, ignoreBOM: true })")
        utf16leDecoderOrNull = d
    }
    return d
}

internal actual fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String {
    // ByteArray on Kotlin/JS is an Int8Array at runtime: view the window without copying.
    val view = bytes.unsafeCast<Int8Array>().subarray(offset, offset + length)
    // WHATWG maps the labels "ascii" and "iso-8859-1" to windows-1252, which turns bytes 0x80..0x9F into characters
    // ('€', ...) instead of U+0080..U+009F (Latin-1) or an error (ASCII). Those two are byte-to-char maps.
    return when (charset) {
        Charset.UTF8 -> utf8Decoder().decode(view).unsafeCast<String>()
        Charset.UTF16BigEndian -> utf16beDecoder().decode(view).unsafeCast<String>()
        Charset.UTF16LittleEndian -> utf16leDecoder().decode(view).unsafeCast<String>()
        Charset.ISOLatin1 -> latin1String(view, length)
        Charset.ASCII -> asciiString(view, length)
        Charset.UTF16,
        Charset.UTF32,
        Charset.UTF32LittleEndian,
        Charset.UTF32BigEndian,
        -> throw UnsupportedOperationException("Not sure how to implement")
    }
}

/** ISO-8859-1: every byte is the code point of the same number. Node's `latin1Slice` does it natively and exactly. */
private fun latin1String(
    view: Int8Array,
    length: Int,
): String {
    val node = nodeBufferOver(view)
    if (node != null) return node.latin1Slice(0, length).unsafeCast<String>()
    return byteMap(view, length, ascii = false)
}

/**
 * US-ASCII: a byte above 0x7F is an error. Bytes that are all ASCII decode as strict UTF-8 into as many characters as
 * bytes; anything else is shorter (a multi-byte sequence) or throws (ill-formed), so it is not ASCII, and the byte map
 * reports the offset of the first byte above 0x7F. One native decode, no pass over the characters.
 */
private fun asciiString(
    view: Int8Array,
    length: Int,
): String {
    val text =
        try {
            utf8Decoder().decode(view).unsafeCast<String>()
        } catch (
            @Suppress("SwallowedException", "TooGenericExceptionCaught") e: Throwable,
        ) {
            null
        }
    if (text != null && text.length == length) return text
    return byteMap(view, length, ascii = true)
}

private fun byteMap(
    view: Int8Array,
    length: Int,
    ascii: Boolean,
): String {
    val chars = CharArray(length)
    for (i in 0 until length) {
        val b = view.asDynamic()[i].unsafeCast<Int>() and BYTE_MASK
        if (ascii && b > ASCII_MAX) {
            throw CharacterDecodingException("byte 0x${b.toString(HEX_RADIX)} at offset $i is not US-ASCII", i)
        }
        chars[i] = b.toChar()
    }
    return chars.concatToString()
}

/** Node's Buffer over the same memory as [view]; null on a runtime without Buffer. */
private fun nodeBufferOver(view: Int8Array): dynamic =
    js("typeof Buffer === 'undefined' ? null : Buffer.from(view.buffer, view.byteOffset, view.length)")

internal actual fun encodeText(
    text: CharSequence,
    charset: Charset,
): ByteArray =
    when (charset) {
        Charset.UTF8 -> text.toString().encodeToByteArray()
        else -> throw UnsupportedOperationException("Unable to encode in $charset. Must use Charset.UTF8")
    }
