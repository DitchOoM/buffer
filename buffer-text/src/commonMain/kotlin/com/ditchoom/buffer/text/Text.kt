package com.ditchoom.buffer.text

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.BufferUnderflowException
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.indexOf
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeBytes
import com.ditchoom.buffer.writeText
import kotlin.math.roundToInt

// Text in a charset other than UTF-8. UTF-8 is `com.ditchoom.buffer.readText(length)` and
// `writeText(text)` in `buffer`; these overloads send UTF-8 there, so one call reads the same either way.
// Everything else stages one array per call, which is fine for the rare non-UTF-8 field.

/**
 * Reads [length] bytes in [charset] and advances the position.
 *
 * [length] is a count of **bytes**, not characters. Malformed input throws and consumes nothing, in UTF-8 too
 * (`MalformedTextException`, as `readText(length, Utf8.Strict)`): the charset form never substitutes, and neither does the one-argument core `readText(length)`.
 *
 * | Charset | JVM | Android | Apple | JS | WASM | Linux |
 * |---------|-----|---------|-------|----|----|----|
 * | UTF8 | yes | yes | yes | yes | yes | yes |
 * | UTF16 | yes | yes | yes | no | yes | no |
 * | UTF16BigEndian, UTF16LittleEndian | yes | yes | yes | yes | yes | read only |
 * | ASCII, ISOLatin1 | yes | yes | yes | yes | yes | read only |
 * | UTF32, UTF32BigEndian, UTF32LittleEndian | yes | yes | no | no | no | no |
 *
 * @throws UnsupportedOperationException if the platform does not support [charset]
 */
fun ReadBuffer.readText(
    length: Int,
    charset: Charset,
): String {
    if (charset == Charset.UTF8) return readText(length, Utf8.Strict)
    if (length < 0 || remaining() < length) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot read $length byte(s) at position ${position()} " +
                "(limit=${limit()}, remaining=${remaining()})",
        )
    }
    val start = position()
    val bytes = readByteArray(length)
    var decoded = false
    try {
        return decodeBytes(bytes, 0, length, charset).also { decoded = true }
    } finally {
        if (!decoded) position(start)
    }
}

/**
 * Writes [text] in [charset] and advances the position by the encoded byte length. Nothing is written
 * when the text cannot be encoded or does not fit.
 *
 * @throws UnsupportedOperationException if the platform does not support [charset]
 * @throws BufferOverflowException if the encoded text does not fit in the remaining space
 */
fun WriteBuffer.writeText(
    text: CharSequence,
    charset: Charset,
): WriteBuffer {
    if (charset == Charset.UTF8) {
        writeText(text, Utf8.Strict)
        return this
    }
    val bytes = encodeText(text, charset)
    // writeBytes writes all or throws; a growable writer grows, so its remaining() is no bound to check here.
    return writeBytes(bytes)
}

/**
 * Encodes this string in [charset] into a fresh [ReadBuffer].
 *
 * Defaults to [BufferFactory.managed] because the backing buffer is dropped without an explicit free
 * (only its slice is returned). Pass a [factory] to control the allocation; with an owning factory the
 * caller is responsible for the backing memory's lifetime.
 */
fun String.toReadBuffer(
    charset: Charset,
    factory: BufferFactory = BufferFactory.managed(),
): ReadBuffer {
    if (this == "") return ReadBuffer.EMPTY_BUFFER
    val buffer = factory.allocate((charset.maxBytesPerChar * length).roundToInt().bytes)
    buffer.writeText(this, charset)
    buffer.resetForRead()
    return buffer.slice()
}

/**
 * Finds the first occurrence of [text] encoded in [charset].
 *
 * @return the index relative to the current position, or -1 if not found
 */
fun ReadBuffer.indexOf(
    text: CharSequence,
    charset: Charset,
): Int {
    if (text.isEmpty()) return 0
    val needle = BufferFactory.Default.allocate((text.length * MAX_BYTES_PER_CHAR).bytes)
    return try {
        needle.writeText(text, charset)
        needle.resetForRead()
        indexOf(needle)
    } finally {
        // The needle may be an owning native buffer; a no-op on GC-managed buffers. Encoding can throw
        // (a charset the platform lacks), so it is inside the try.
        needle.freeNativeMemory()
    }
}

private const val MAX_BYTES_PER_CHAR = 4

/** Decodes `bytes[offset, offset + length)` in [charset]; strict, so malformed input throws. */
internal expect fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String

/** Encodes [text] in [charset]; strict, so an unmappable character throws. */
internal expect fun encodeText(
    text: CharSequence,
    charset: Charset,
): ByteArray
