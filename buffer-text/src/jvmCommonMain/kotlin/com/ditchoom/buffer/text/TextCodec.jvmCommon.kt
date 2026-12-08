package com.ditchoom.buffer.text

import com.ditchoom.buffer.Charset
import java.nio.ByteBuffer
import java.nio.CharBuffer

internal actual fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String {
    val decoder = charset.toDecoder()
    decoder.reset()
    // The decoder reports malformed input and unmappable characters (see DefaultDecoder).
    return decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
}

internal actual fun encodeText(
    text: CharSequence,
    charset: Charset,
): ByteArray {
    val encoder = charset.toEncoder()
    encoder.reset()
    // Malformed input or an unmappable character surfaces as the JDK's typed CharacterCodingException
    // rather than a silently substituted encoding.
    val encoded = encoder.encode(CharBuffer.wrap(text))
    val out = ByteArray(encoded.remaining())
    encoded.get(out)
    return out
}
