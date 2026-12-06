package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.nio.charset.MalformedInputException

internal actual fun encodeUtf8SubstitutingToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
    startPosition: Int,
    limit: Int,
): Int =
    encodeUtf8Chars(
        text.length,
        startPosition,
        limit,
        charAt = { text[it].code },
        put = { at, byte -> destination.put(at, byte) },
        unpaired = { pos -> putUtf8Replacement(pos, limit) { at, byte -> destination.put(at, byte) } },
    )

internal actual fun encodeUtf8RejectingToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
    startPosition: Int,
    limit: Int,
): Int =
    encodeUtf8Chars(
        text.length,
        startPosition,
        limit,
        charAt = { text[it].code },
        put = { at, byte -> destination.put(at, byte) },
        unpaired = { _ -> throw MalformedInputException(1) },
    )
