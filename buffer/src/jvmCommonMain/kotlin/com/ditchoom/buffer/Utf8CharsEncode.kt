// UTF-8 is defined in terms of bit patterns (0x80/0xC0/0xE0/0xF0 lead bytes, 0x3F continuation mask,
// 0xD800..0xDFFF surrogates); naming each would obscure the encoding rather than clarify it.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

/**
 * Encodes chars `[0, count)` read through [charAt] as UTF-8, storing each byte through [put] at its
 * position, from [startPosition] and never at or past [limit]. Returns the new position. An unpaired
 * surrogate at a position goes to [unpaired], which returns the next position (or throws). Throws
 * [BufferOverflowException] before storing past [limit].
 *
 * ASCII runs in loops of their own: leading ASCII in the first (all of it, for ASCII text), every later
 * run in one nested in the general loop. One loop body holding every sequence length is one C2 stops
 * unrolling once the text uses more than one of them, which made mostly-ASCII text cost more per char
 * than all-CJK text; nesting the leading run too cost ASCII text up to a third.
 *
 * A char goes into a local before [put] sees it: Kotlin boxes an inline lambda's call passed straight
 * as another's argument (16 B a char).
 */
@Suppress("CyclomaticComplexMethod", "LongParameterList", "ThrowsCount") // one overflow check per sequence length
internal inline fun encodeUtf8Chars(
    count: Int,
    startPosition: Int,
    limit: Int,
    charAt: (Int) -> Int,
    put: (Int, Byte) -> Unit,
    unpaired: (Int) -> Int,
): Int {
    var pos = startPosition
    var i = 0
    // Leading ASCII in a loop of its own, the whole text when it is all ASCII.
    while (i < count) {
        val ascii = charAt(i)
        if (ascii >= 0x80) break
        if (pos >= limit) throw utf8Overflow(pos, limit)
        put(pos, ascii.toByte())
        pos += 1
        i += 1
    }
    while (i < count) {
        val c = charAt(i)
        when {
            c < 0x80 -> {
                if (pos >= limit) throw utf8Overflow(pos, limit)
                put(pos, c.toByte())
                pos += 1
                i += 1
                // The rest of an ASCII run in a loop of its own, counted on i.
                while (i < count) {
                    val ascii = charAt(i)
                    if (ascii >= 0x80) break
                    if (pos >= limit) throw utf8Overflow(pos, limit)
                    put(pos, ascii.toByte())
                    pos += 1
                    i += 1
                }
                continue
            }
            c < 0x800 -> {
                if (pos + 2 > limit) throw utf8Overflow(pos, limit)
                put(pos, (0xC0 or (c ushr 6)).toByte())
                put(pos + 1, (0x80 or (c and 0x3F)).toByte())
                pos += 2
            }
            c < 0xD800 || c >= 0xE000 -> {
                if (pos + 3 > limit) throw utf8Overflow(pos, limit)
                put(pos, (0xE0 or (c ushr 12)).toByte())
                put(pos + 1, (0x80 or ((c ushr 6) and 0x3F)).toByte())
                put(pos + 2, (0x80 or (c and 0x3F)).toByte())
                pos += 3
            }
            c < 0xDC00 && i + 1 < count && charAt(i + 1) in 0xDC00..0xDFFF -> {
                val cp = 0x10000 + ((c - 0xD800) shl 10) + (charAt(i + 1) - 0xDC00)
                if (pos + 4 > limit) throw utf8Overflow(pos, limit)
                put(pos, (0xF0 or (cp ushr 18)).toByte())
                put(pos + 1, (0x80 or ((cp ushr 12) and 0x3F)).toByte())
                put(pos + 2, (0x80 or ((cp ushr 6) and 0x3F)).toByte())
                put(pos + 3, (0x80 or (cp and 0x3F)).toByte())
                pos += 4
                i += 1
            }
            else -> pos = unpaired(pos)
        }
        i += 1
    }
    return pos
}

/** Stores U+FFFD (EF BF BD) at [pos] through [put] and returns the next position: the [Utf8.Lenient] substitution. */
internal inline fun putUtf8Replacement(
    pos: Int,
    limit: Int,
    put: (Int, Byte) -> Unit,
): Int {
    if (pos + 3 > limit) throw utf8Overflow(pos, limit)
    put(pos, 0xEF.toByte())
    put(pos + 1, 0xBF.toByte())
    put(pos + 2, 0xBD.toByte())
    return pos + 3
}

internal fun utf8Overflow(
    pos: Int,
    limit: Int,
): BufferOverflowException = BufferOverflowException("Buffer overflow: UTF-8 write at position $pos (limit=$limit)")
