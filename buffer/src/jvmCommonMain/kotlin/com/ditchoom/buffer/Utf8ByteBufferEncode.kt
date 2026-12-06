package com.ditchoom.buffer

import java.nio.ByteBuffer

// For a direct buffer with no native address (Android, JDK 8-20 without `--add-opens`, a fat jar that
// dropped `Multi-Release`). These replaced a `CharsetEncoder` over `CharBuffer.wrap(text)`, which
// allocated the wrapper (56 B) on every write. Each byte is an absolute put, so the buffer's position
// never moves. The JVM reads the text through its char window (see Utf8CharWindow.kt); Android reads it
// in place, as ART has no process-wide `String.charAt` profile for a window to avoid.

/**
 * Encodes [text] as UTF-8 with U+FFFD for each unpaired surrogate (the [Utf8.Lenient] bytes) into
 * [destination] from [startPosition], never at or past [limit]. Returns the new position. Throws
 * [BufferOverflowException] before writing past [limit].
 */
internal expect fun encodeUtf8SubstitutingToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
    startPosition: Int,
    limit: Int,
): Int

/**
 * [encodeUtf8SubstitutingToByteBuffer] for `writeString(UTF-8)`: an unpaired surrogate throws
 * [java.nio.charset.MalformedInputException] where it is met. Either throw may leave a partial
 * encoding past [startPosition].
 */
internal expect fun encodeUtf8RejectingToByteBuffer(
    text: CharSequence,
    destination: ByteBuffer,
    startPosition: Int,
    limit: Int,
): Int
