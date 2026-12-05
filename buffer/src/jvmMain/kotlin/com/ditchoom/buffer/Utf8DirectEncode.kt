// UTF-8 is defined in terms of bit patterns (0x80/0xC0/0xE0/0xF0 lead bytes, 0x3F continuation mask,
// 0xD800..0xDFFF surrogates); naming each would obscure the encoding rather than clarify it.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

// SHADOW TWIN: an identical copy lives in src/jvm21Main. The algorithm is JDK-agnostic; only the
// directPutByte it binds to differs (Unsafe on JVM 8-20, FFM in the jvm21 copy). The
// multi-release JAR loads the jvm21 copy on JDK 21+, exactly like DirectUncheckedAccess.kt. Keep in sync.

import java.nio.charset.MalformedInputException

/**
 * Encodes [text] as UTF-8 straight into native memory at [base] + index, starting at [startPosition]
 * and never writing at or past [limit]. Returns the new position (one-past the last byte written).
 *
 * The write-side counterpart to the [directGetByte] read fast path: each scalar's 1–4 UTF-8 bytes go
 * through [directPutByte] — a raw native store with no per-byte `java.nio.Buffer.session()` check.
 *
 * From its first char above U+00FF on, text longer than [DIRECT_CHARS] is copied a window at a time
 * into a per-thread char array and encoded from there. Reading it char by char through
 * `CharSequence.get` costs a call per char whenever C2 judges `String.charAt`'s UTF-16 branch
 * cold — a call its process-wide profile makes, not this text — which measured 1.7–4× slower and
 * bimodal across forks for non-Latin-1 text. Latin-1 text never takes the window.
 *
 * Behaviour matches the REPORT-mode `CharsetEncoder` it replaces:
 *  - a lone/unpaired surrogate throws [MalformedInputException] (no substitution), and
 *  - running out of window throws [BufferOverflowException] before writing past [limit].
 * On either throw the destination may hold a partial encoding and the caller's position is unchanged.
 */
internal fun encodeUtf8ToNative(
    text: CharSequence,
    startPosition: Int,
    limit: Int,
    base: Long,
): Int = encodeUtf8Windowed(text, startPosition, limit, base) { _ -> throw MalformedInputException(1) }

/**
 * Substituting twin of [encodeUtf8ToNative]: an unpaired surrogate writes U+FFFD (EF BF BD) instead
 * of throwing — the [com.ditchoom.buffer.Utf8.Lenient] contract. Produces byte-for-byte the output
 * of `Utf8TextEncoder.encodeSubstituting`, with no staging array.
 */
internal fun encodeUtf8LenientToNative(
    text: CharSequence,
    startPosition: Int,
    limit: Int,
    base: Long,
): Int =
    encodeUtf8Windowed(text, startPosition, limit, base) { pos ->
        if (pos + 3 > limit) throw overflow(pos, limit)
        directPutByte(base + pos, 0xEF.toByte())
        directPutByte(base + pos + 1, 0xBF.toByte())
        directPutByte(base + pos + 2, 0xBD.toByte())
        pos + 3
    }

// Chars up to the first one above U+00FF are read in place: a String holding only those is Latin-1
// backed, and String.charAt's Latin-1 branch is the one C2 keeps inline. From the first char above
// U+00FF on (necessarily a UTF-16-backed String), a short rest is read in place and a longer one a
// window at a time; a high surrogate ending a window waits for the next, so a pair is never split.
private inline fun encodeUtf8Windowed(
    text: CharSequence,
    startPosition: Int,
    limit: Int,
    base: Long,
    unpaired: (Int) -> Int,
): Int {
    val length = text.length
    val latin1 = encodeLatin1Prefix(text, length, startPosition, limit, base)
    var from = (latin1 ushr Int.SIZE_BITS).toInt()
    var pos = latin1.toInt()
    if (length - from <= DIRECT_CHARS) {
        val first = from
        return encodeChars(length - first, pos, limit, base, { text[first + it].code }, unpaired)
    }
    val window = textWindow.get()
    while (from < length) {
        var count = minOf(window.size, length - from)
        if (from + count < length && Character.isHighSurrogate(text[from + count - 1])) count--
        if (text is String) {
            text.toCharArray(window, 0, from, from + count)
        } else {
            for (k in 0 until count) window[k] = text[from + k]
        }
        pos = encodeChars(count, pos, limit, base, { window[it].code }, unpaired)
        from += count
    }
    return pos
}

// Encodes chars below U+0100 in place, stopping at the first above it. Returns `(next char shl 32)
// or next position`.
private fun encodeLatin1Prefix(
    text: CharSequence,
    length: Int,
    startPosition: Int,
    limit: Int,
    base: Long,
): Long {
    var pos = startPosition
    var i = 0
    while (i < length) {
        val c = text[i].code
        if (c < 0x80) {
            if (pos >= limit) throw overflow(pos, limit)
            directPutByte(base + pos, c.toByte())
            pos += 1
        } else if (c < 0x100) {
            if (pos + 2 > limit) throw overflow(pos, limit)
            directPutByte(base + pos, (0xC0 or (c ushr 6)).toByte())
            directPutByte(base + pos + 1, (0x80 or (c and 0x3F)).toByte())
            pos += 2
        } else {
            break
        }
        i++
    }
    return (i.toLong() shl Int.SIZE_BITS) or pos.toLong()
}

/**
 * Encodes chars `[0, count)` read through [charAt] at [base] + [startPosition], never at or past
 * [limit]; an unpaired surrogate at a position is handed to [unpaired], which returns the next one.
 * The one when-branch per UTF-8 sequence length (1-4 bytes) plus the surrogate-pair path drive
 * detekt's CyclomaticComplexMethod count, intrinsic to a single-pass encoder.
 */
@Suppress("CyclomaticComplexMethod", "LongParameterList", "ThrowsCount") // one overflow check per sequence length
private inline fun encodeChars(
    count: Int,
    startPosition: Int,
    limit: Int,
    base: Long,
    charAt: (Int) -> Int,
    unpaired: (Int) -> Int,
): Int {
    var pos = startPosition
    var i = 0
    while (i < count) {
        val c = charAt(i)
        when {
            c < 0x80 -> {
                if (pos >= limit) throw overflow(pos, limit)
                directPutByte(base + pos, c.toByte())
                pos += 1
            }
            c < 0x800 -> {
                if (pos + 2 > limit) throw overflow(pos, limit)
                directPutByte(base + pos, (0xC0 or (c ushr 6)).toByte())
                directPutByte(base + pos + 1, (0x80 or (c and 0x3F)).toByte())
                pos += 2
            }
            c < 0xD800 || c >= 0xE000 -> {
                // BMP scalar (excludes the surrogate range 0xD800..0xDFFF): 3 bytes.
                if (pos + 3 > limit) throw overflow(pos, limit)
                directPutByte(base + pos, (0xE0 or (c ushr 12)).toByte())
                directPutByte(base + pos + 1, (0x80 or ((c ushr 6) and 0x3F)).toByte())
                directPutByte(base + pos + 2, (0x80 or (c and 0x3F)).toByte())
                pos += 3
            }
            c < 0xDC00 && i + 1 < count && charAt(i + 1) in 0xDC00..0xDFFF -> {
                // High surrogate with a real low surrogate: one supplementary scalar, 4 bytes.
                val cp = 0x10000 + ((c - 0xD800) shl 10) + (charAt(i + 1) - 0xDC00)
                if (pos + 4 > limit) throw overflow(pos, limit)
                directPutByte(base + pos, (0xF0 or (cp ushr 18)).toByte())
                directPutByte(base + pos + 1, (0x80 or ((cp ushr 12) and 0x3F)).toByte())
                directPutByte(base + pos + 2, (0x80 or ((cp ushr 6) and 0x3F)).toByte())
                directPutByte(base + pos + 3, (0x80 or (cp and 0x3F)).toByte())
                pos += 4
                i += 1 // consumed the low surrogate as well
            }
            else -> pos = unpaired(pos) // lone high or lone low surrogate
        }
        i += 1
    }
    return pos
}

private const val DIRECT_CHARS = 32

private const val WINDOW_CHARS = 512

// One window per thread, allocated on the thread's first long encode and reused after.
private val textWindow: ThreadLocal<CharArray> = ThreadLocal.withInitial { CharArray(WINDOW_CHARS) }

private fun overflow(
    pos: Int,
    limit: Int,
): BufferOverflowException =
    BufferOverflowException(
        "Buffer overflow: cannot write UTF-8 string, ran out of window at position $pos (limit=$limit)",
    )
