package com.ditchoom.buffer

/**
 * Encodes [text] as UTF-8 with U+FFFD for each unpaired surrogate (the [Utf8.Lenient] bytes) into
 * [array] at `[arrayOffset] + index`, from [startPosition], never at or past [limit]. Returns the
 * new position. Throws [BufferOverflowException] before writing past [limit]; the caller's position
 * is then unchanged.
 *
 * The JVM reads the text a window of chars at a time (see Utf8CharWindow.kt); Android reads short
 * text in place, as ART has no process-wide `String.charAt` profile for a window to avoid.
 */
internal expect fun encodeUtf8SubstitutingToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
): Int

/**
 * [encodeUtf8SubstitutingToArray] for `writeString(UTF-8)`: an unpaired surrogate throws
 * [java.nio.charset.MalformedInputException] where it is met, in the one pass. Either throw may leave a
 * partial encoding past the caller's position, which is unchanged, as on the native path.
 */
internal expect fun encodeUtf8RejectingToArray(
    text: CharSequence,
    array: ByteArray,
    arrayOffset: Int,
    startPosition: Int,
    limit: Int,
): Int
