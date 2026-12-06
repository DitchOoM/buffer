// 0x80/0x100 are the ASCII and Latin-1 bounds, 0xC0/0x80/0x3F the 2-byte UTF-8 bit patterns.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import java.nio.charset.MalformedInputException

// The heap twin of the native encoder. Latin-1 text and short text are read in place; long non-Latin-1
// text goes through a per-thread char window, a bulk getChars rather than a call per char.

internal actual fun encodeUtf8SubstitutingToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
): Int =
    encodeToArray(text, array, arrayOffset, startPosition, limit) { pos ->
        putUtf8Replacement(pos, limit) { at, byte -> array[arrayOffset + at] = byte }
    }

internal actual fun encodeUtf8RejectingToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
): Int = encodeToArray(text, array, arrayOffset, startPosition, limit) { _ -> throw MalformedInputException(1) }

@Suppress("LongParameterList")
private inline fun encodeToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
    unpaired: (Int) -> Int,
): Int {
    val length = text.length
    var pos = startPosition
    var from = 0
    // Latin-1 in place.
    while (from < length) {
        val c = text[from].code
        if (c < 0x80) {
            if (pos >= limit) throw utf8Overflow(pos, limit)
            array[arrayOffset + pos] = c.toByte()
            pos += 1
        } else if (c < 0x100) {
            if (pos + 2 > limit) throw utf8Overflow(pos, limit)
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
        return encodeUtf8Chars(
            length - first,
            pos,
            limit,
            { text[first + it].code },
            { at, byte -> array[arrayOffset + at] = byte },
            unpaired,
        )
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
        pos =
            encodeUtf8Chars(
                count,
                pos,
                limit,
                charAt = { window[it].code },
                put = { at, byte -> array[arrayOffset + at] = byte },
                unpaired = unpaired,
            )
        from += count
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
