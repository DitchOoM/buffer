// UTF-8 is defined in terms of bit patterns (0x80/0xC0/0xE0/0xF0 lead bytes, 0x3F continuation mask,
// 0xD800..0xDFFF surrogates); naming each would obscure the encoding rather than clarify it.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Encodes [text] as UTF-8 with U+FFFD for each unpaired surrogate (the [Utf8.Lenient] bytes) into
 * [destination] by absolute puts from [startPosition], never at or past [limit]. Returns the new
 * position. Throws [BufferOverflowException] before writing past [limit]; [destination]'s position
 * is never moved.
 *
 * For a direct buffer with no native address (Android, JDK 8-20 without `--add-opens`, a fat jar
 * that dropped `Multi-Release`). It replaced a `CharsetEncoder` over `CharBuffer.wrap(text)`, which
 * allocated the wrapper (56 B) on every write.
 */
@Suppress("CyclomaticComplexMethod", "ThrowsCount") // one overflow check per sequence length
internal fun encodeUtf8SubstitutingToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
    startPosition: Int,
    limit: Int,
): Int {
    val count = text.length
    var pos = startPosition
    var i = 0
    while (i < count) {
        val c = text[i].code
        when {
            c < 0x80 -> {
                if (pos >= limit) throw byteBufferOverflow(pos, limit)
                destination.put(pos, c.toByte())
                pos += 1
            }
            c < 0x800 -> {
                if (pos + 2 > limit) throw byteBufferOverflow(pos, limit)
                destination.put(pos, (0xC0 or (c ushr 6)).toByte())
                destination.put(pos + 1, (0x80 or (c and 0x3F)).toByte())
                pos += 2
            }
            c < 0xD800 || c >= 0xE000 -> {
                if (pos + 3 > limit) throw byteBufferOverflow(pos, limit)
                destination.put(pos, (0xE0 or (c ushr 12)).toByte())
                destination.put(pos + 1, (0x80 or ((c ushr 6) and 0x3F)).toByte())
                destination.put(pos + 2, (0x80 or (c and 0x3F)).toByte())
                pos += 3
            }
            c < 0xDC00 && i + 1 < count && text[i + 1].code in 0xDC00..0xDFFF -> {
                val cp = 0x10000 + ((c - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
                if (pos + 4 > limit) throw byteBufferOverflow(pos, limit)
                destination.put(pos, (0xF0 or (cp ushr 18)).toByte())
                destination.put(pos + 1, (0x80 or ((cp ushr 12) and 0x3F)).toByte())
                destination.put(pos + 2, (0x80 or ((cp ushr 6) and 0x3F)).toByte())
                destination.put(pos + 3, (0x80 or (cp and 0x3F)).toByte())
                pos += 4
                i += 1
            }
            else -> {
                // An unpaired surrogate: U+FFFD.
                if (pos + 3 > limit) throw byteBufferOverflow(pos, limit)
                destination.put(pos, 0xEF.toByte())
                destination.put(pos + 1, 0xBF.toByte())
                destination.put(pos + 2, 0xBD.toByte())
                pos += 3
            }
        }
        i += 1
    }
    return pos
}

private fun byteBufferOverflow(
    pos: Int,
    limit: Int,
): BufferOverflowException = BufferOverflowException("Buffer overflow: UTF-8 write at position $pos (limit=$limit)")
