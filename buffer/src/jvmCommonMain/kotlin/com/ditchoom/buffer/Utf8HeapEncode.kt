// UTF-8 is defined in terms of bit patterns (0x80/0xC0/0xE0/0xF0 lead bytes, 0x3F continuation mask,
// 0xD800..0xDFFF surrogates); naming each would obscure the encoding rather than clarify it.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

/**
 * Encodes [text] as UTF-8 with U+FFFD for each unpaired surrogate (the [Utf8.Lenient] bytes) into
 * [array] at `[arrayOffset] + index`, from [startPosition], never at or past [limit]. Returns the
 * new position. Throws [BufferOverflowException] before writing past [limit]; the caller's position
 * is then unchanged.
 *
 * The heap twin of the native encoder in Utf8DirectEncode.kt. It replaced a `CharsetEncoder` over
 * `CharBuffer.wrap(text)`, which allocated the wrapper (56 B) on every write and read the text a char
 * at a time through the wrapper anyway. Long non-Latin-1 text goes through a per-thread char window
 * for the same reason the native encoder's does.
 */
internal fun encodeUtf8SubstitutingToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
): Int {
    val length = text.length
    var pos = startPosition
    var from = 0
    // Latin-1 in place: a String holding only these chars is Latin-1 backed and charAt stays inline.
    while (from < length) {
        val c = text[from].code
        if (c < 0x80) {
            if (pos >= limit) throw heapOverflow(pos, limit)
            array[arrayOffset + pos] = c.toByte()
            pos += 1
        } else if (c < 0x100) {
            if (pos + 2 > limit) throw heapOverflow(pos, limit)
            array[arrayOffset + pos] = (0xC0 or (c ushr 6)).toByte()
            array[arrayOffset + pos + 1] = (0x80 or (c and 0x3F)).toByte()
            pos += 2
        } else {
            break
        }
        from++
    }
    if (length - from <= HEAP_DIRECT_CHARS) {
        val first = from
        return encodeCharsToArray(length - first, array, arrayOffset, pos, limit) { text[first + it].code }
    }
    val window = heapTextWindow.get()
    while (from < length) {
        var count = minOf(window.size, length - from)
        if (from + count < length && Character.isHighSurrogate(text[from + count - 1])) count--
        if (text is String) {
            text.toCharArray(window, 0, from, from + count)
        } else {
            for (k in 0 until count) window[k] = text[from + k]
        }
        pos = encodeCharsToArray(count, array, arrayOffset, pos, limit) { window[it].code }
        from += count
    }
    return pos
}

// Chars [0, count) read through charAt, written at array[arrayOffset + position].
@Suppress("CyclomaticComplexMethod", "ThrowsCount") // one overflow check per sequence length
private inline fun encodeCharsToArray(
    count: Int,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
    charAt: (Int) -> Int,
): Int {
    var pos = startPosition
    var i = 0
    while (i < count) {
        val c = charAt(i)
        val at = arrayOffset + pos
        when {
            c < 0x80 -> {
                if (pos >= limit) throw heapOverflow(pos, limit)
                array[at] = c.toByte()
                pos += 1
            }
            c < 0x800 -> {
                if (pos + 2 > limit) throw heapOverflow(pos, limit)
                array[at] = (0xC0 or (c ushr 6)).toByte()
                array[at + 1] = (0x80 or (c and 0x3F)).toByte()
                pos += 2
            }
            c < 0xD800 || c >= 0xE000 -> {
                if (pos + 3 > limit) throw heapOverflow(pos, limit)
                array[at] = (0xE0 or (c ushr 12)).toByte()
                array[at + 1] = (0x80 or ((c ushr 6) and 0x3F)).toByte()
                array[at + 2] = (0x80 or (c and 0x3F)).toByte()
                pos += 3
            }
            c < 0xDC00 && i + 1 < count && charAt(i + 1) in 0xDC00..0xDFFF -> {
                val cp = 0x10000 + ((c - 0xD800) shl 10) + (charAt(i + 1) - 0xDC00)
                if (pos + 4 > limit) throw heapOverflow(pos, limit)
                array[at] = (0xF0 or (cp ushr 18)).toByte()
                array[at + 1] = (0x80 or ((cp ushr 12) and 0x3F)).toByte()
                array[at + 2] = (0x80 or ((cp ushr 6) and 0x3F)).toByte()
                array[at + 3] = (0x80 or (cp and 0x3F)).toByte()
                pos += 4
                i += 1
            }
            else -> {
                // An unpaired surrogate: U+FFFD.
                if (pos + 3 > limit) throw heapOverflow(pos, limit)
                array[at] = 0xEF.toByte()
                array[at + 1] = 0xBF.toByte()
                array[at + 2] = 0xBD.toByte()
                pos += 3
            }
        }
        i += 1
    }
    return pos
}

private const val HEAP_DIRECT_CHARS = 32

private const val HEAP_WINDOW_CHARS = 512

// An anonymous subclass, not ThreadLocal.withInitial: this file also runs on Android below API 26.
private val heapTextWindow: ThreadLocal<CharArray> =
    object : ThreadLocal<CharArray>() {
        override fun initialValue(): CharArray = CharArray(HEAP_WINDOW_CHARS)
    }

private fun heapOverflow(
    pos: Int,
    limit: Int,
): BufferOverflowException = BufferOverflowException("Buffer overflow: cannot write UTF-8 string at position $pos (limit=$limit)")
