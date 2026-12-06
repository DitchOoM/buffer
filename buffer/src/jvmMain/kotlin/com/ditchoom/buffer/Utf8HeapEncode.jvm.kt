package com.ditchoom.buffer

import java.nio.charset.MalformedInputException

// The heap twin of the native encoder in Utf8DirectEncode.kt, through the same per-thread char window.

internal actual fun encodeUtf8SubstitutingToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
): Int =
    encodeWindowedToArray(text, array, arrayOffset, startPosition, limit) { pos ->
        putUtf8Replacement(pos, limit) { at, byte -> array[arrayOffset + at] = byte }
    }

internal actual fun encodeUtf8RejectingToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
): Int = encodeWindowedToArray(text, array, arrayOffset, startPosition, limit) { _ -> throw MalformedInputException(1) }

@Suppress("LongParameterList")
private inline fun encodeWindowedToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
    unpaired: (Int) -> Int,
): Int {
    val length = text.length
    var pos = startPosition
    if (length == 0) return pos
    val window = utf8Window.get()
    var from = 0
    while (from < length) {
        val count = text.copyToWindow(window, from)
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
