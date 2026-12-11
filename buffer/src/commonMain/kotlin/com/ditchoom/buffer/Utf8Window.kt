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
}
