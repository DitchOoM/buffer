package com.ditchoom.buffer.text

import com.ditchoom.buffer.Charset
import java.nio.charset.CharsetDecoder
import java.nio.charset.CharsetEncoder
import java.nio.charset.CodingErrorAction

/** The JDK encoder for this charset, one per thread; a caller must [CharsetEncoder.reset] it before use. */
fun Charset.toEncoder(): CharsetEncoder =
    when (this) {
        Charset.UTF8 -> utf8Encoder
        Charset.UTF16 -> utf16Encoder
        Charset.UTF16BigEndian -> utf16BEEncoder
        Charset.UTF16LittleEndian -> utf16LEEncoder
        Charset.ASCII -> utfAsciiEncoder
        Charset.ISOLatin1 -> utfISOLatin1Encoder
        Charset.UTF32 -> utf32Encoder
        Charset.UTF32LittleEndian -> utf32LEEncoder
        Charset.UTF32BigEndian -> utf32BEEncoder
    }.get()

/** The JDK decoder for this charset, one per thread, set to report malformed input. */
internal fun Charset.toDecoder(): CharsetDecoder =
    when (this) {
        Charset.UTF8 -> utf8Decoder
        Charset.UTF16 -> utf16Decoder
        Charset.UTF16BigEndian -> utf16BEDecoder
        Charset.UTF16LittleEndian -> utf16LEDecoder
        Charset.ASCII -> utfAsciiDecoder
        Charset.ISOLatin1 -> utfISOLatin1Decoder
        Charset.UTF32 -> utf32Decoder
        Charset.UTF32LittleEndian -> utf32LEDecoder
        Charset.UTF32BigEndian -> utf32BEDecoder
    }.get()

internal class DefaultEncoder(
    private val charset: java.nio.charset.Charset,
) : ThreadLocal<CharsetEncoder>() {
    override fun initialValue(): CharsetEncoder? = charset.newEncoder()

    override fun get(): CharsetEncoder = super.get()!!
}

internal class DefaultDecoder(
    private val charset: java.nio.charset.Charset,
) : ThreadLocal<CharsetDecoder>() {
    override fun initialValue(): CharsetDecoder =
        charset
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

    override fun get(): CharsetDecoder = super.get()!!
}

internal val utf8Encoder = DefaultEncoder(Charsets.UTF_8)
internal val utf16Encoder = DefaultEncoder(Charsets.UTF_16)
internal val utf16BEEncoder = DefaultEncoder(Charsets.UTF_16BE)
internal val utf16LEEncoder = DefaultEncoder(Charsets.UTF_16LE)
internal val utfAsciiEncoder = DefaultEncoder(Charsets.US_ASCII)
internal val utfISOLatin1Encoder = DefaultEncoder(Charsets.ISO_8859_1)
internal val utf32Encoder = DefaultEncoder(Charsets.UTF_32)
internal val utf32LEEncoder = DefaultEncoder(Charsets.UTF_32LE)
internal val utf32BEEncoder = DefaultEncoder(Charsets.UTF_32BE)

internal val utf8Decoder = DefaultDecoder(Charsets.UTF_8)
internal val utf16Decoder = DefaultDecoder(Charsets.UTF_16)
internal val utf16BEDecoder = DefaultDecoder(Charsets.UTF_16BE)
internal val utf16LEDecoder = DefaultDecoder(Charsets.UTF_16LE)
internal val utfAsciiDecoder = DefaultDecoder(Charsets.US_ASCII)
internal val utfISOLatin1Decoder = DefaultDecoder(Charsets.ISO_8859_1)
internal val utf32Decoder = DefaultDecoder(Charsets.UTF_32)
internal val utf32LEDecoder = DefaultDecoder(Charsets.UTF_32LE)
internal val utf32BEDecoder = DefaultDecoder(Charsets.UTF_32BE)
