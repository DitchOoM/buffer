package com.ditchoom.buffer

/**
 * The library's UTF-8 validation and substitution over a byte window, for the modules that move
 * bytes through their own segments (the kotlinx-io bridges) and must agree with `readText`
 * byte for byte: the same WHATWG maximal-subpart rule on every platform.
 */
@InternalBufferApi
object Utf8Window {
    /** [firstMalformedOffset] when the window is well-formed. */
    const val WELL_FORMED: Int = Utf8TextDecoder.WELL_FORMED

    /**
     * Window-relative offset of the start of the first ill-formed subsequence of
     * `bytes[offset until offset + length]`, or [WELL_FORMED]. A sequence cut off by the end of
     * the window is ill-formed, and starts at its lead byte.
     */
    fun firstMalformedOffset(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): Int = Utf8TextDecoder.firstMalformedOffset(bytes, offset, length)

    /** The window decoded with U+FFFD for every ill-formed subsequence, as `Utf8.Lenient.readText` decodes it. */
    fun decodeSubstituting(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): String = Utf8TextDecoder.decodeSubstituting(bytes, offset, length)

    /**
     * [firstMalformedOffset] over the absolute range `[offset, offset + length)` of [buffer], heap or
     * direct, with no staging copy and no allocation: a word-at-a-time pass on the JVM, one native pass on
     * Apple and Linux. Does not move [buffer]'s position.
     */
    fun firstMalformedOffset(
        buffer: ReadBuffer,
        offset: Int,
        length: Int,
    ): Int =
        when (val progress = buffer.validateUtf8(offset, length)) {
            is Utf8Progress.Malformed -> progress.at
            is Utf8Progress.Valid -> if (progress.isBoundary) WELL_FORMED else length - progress.pendingBytes
        }

    /**
     * Validates one chunk of a UTF-8 stream, resuming from [from] (the previous chunk's
     * [Utf8Progress.Valid]; [Utf8Progress.Valid.Start] for the first). Finish a stream with
     * `(result as Valid).isBoundary`: a cut-off last sequence is [Utf8Progress.Valid], not an error.
     */
    fun validate(
        buffer: ReadBuffer,
        offset: Int,
        length: Int,
        from: Utf8Progress.Valid = Utf8Progress.Valid.Start,
    ): Utf8Progress = buffer.validateUtf8(offset, length, from)
}
