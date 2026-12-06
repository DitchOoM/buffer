package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.nio.charset.MalformedInputException

internal actual fun encodeUtf8SubstitutingToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
    startPosition: Int,
    limit: Int,
): Int =
    encodeWindowedToByteBuffer(text, destination, startPosition, limit) { pos ->
        putUtf8Replacement(pos, limit) { at, byte -> destination.put(at, byte) }
    }

internal actual fun encodeUtf8RejectingToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
    startPosition: Int,
    limit: Int,
): Int = encodeWindowedToByteBuffer(text, destination, startPosition, limit) { _ -> throw MalformedInputException(1) }

private inline fun encodeWindowedToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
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
                put = { at, byte -> destination.put(at, byte) },
                unpaired = unpaired,
            )
        from += count
    }
    return pos
}
