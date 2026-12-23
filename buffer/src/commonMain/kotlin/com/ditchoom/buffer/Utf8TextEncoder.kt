package com.ditchoom.buffer

import kotlin.jvm.JvmInline

/**
 * Common reference implementation of the [TextEncoding] UTF-8 contract: sizing, validation,
 * and substituting encode. This is the single source of truth for the bytes every platform
 * must produce — platform fast paths may override [WriteBuffer.writeText] but MUST match
 * these bytes exactly (pinned by the cross-platform vectors in `TextEncodingTests`).
 *
 * Platform staging encoders cannot serve this role: `String.encodeToByteArray()` substitutes
 * U+FFFD (3 bytes) on Kotlin/Native and JS but `?` (1 byte) on Kotlin/JVM, which would break
 * the size == bytes-written invariant across platforms.
 */
internal object Utf8TextEncoder {
    /** Largest code point encoded as a single UTF-8 byte (`0x7F`). */
    private const val ONE_BYTE_MAX = 0x7F

    /** Largest code point encoded as two UTF-8 bytes (`0x7FF`). */
    private const val TWO_BYTE_MAX = 0x7FF

    /** UTF-8 byte count for a BMP code point above [TWO_BYTE_MAX] — and for U+FFFD itself. */
    private const val THREE_BYTES = 3

    /** UTF-8 byte count for a supplementary code point (surrogate pair). */
    private const val FOUR_BYTES = 4

    /** U+FFFD REPLACEMENT CHARACTER encoded as UTF-8. */
    private val REPLACEMENT = byteArrayOf(0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte())

    private const val CONTINUATION_MARKER = 0x80
    private const val CONTINUATION_PAYLOAD_MASK = 0x3F
    private const val TWO_BYTE_LEAD = 0xC0
    private const val THREE_BYTE_LEAD = 0xE0
    private const val FOUR_BYTE_LEAD = 0xF0
    private const val CONTINUATION_SHIFT = 6

    /** Payload bit offsets of the 2nd/1st continuation byte in a 4-byte sequence. */
    private const val SECOND_CONTINUATION_SHIFT = CONTINUATION_SHIFT * 2
    private const val FOUR_BYTE_LEAD_SHIFT = CONTINUATION_SHIFT * 3
    private const val SUPPLEMENTARY_BASE = 0x10000
    private const val SURROGATE_SHIFT = 10

    /**
     * Exact byte count of [encodeSubstituting] — the size half of the invariant.
     * Unpaired surrogates cost [THREE_BYTES], the U+FFFD substitution cost.
     */
    fun sizeSubstituting(text: CharSequence): Int = scanUtf8(text).substitutingSize

    /**
     * Index of the first unpaired surrogate in [text], or -1 if the text is well-formed UTF-16.
     * Internal sentinel only — public API surfaces this as [TextOutcome.Malformed].
     */
    fun firstMalformedIndex(text: CharSequence): Int = scanUtf8(text).fold(wellFormed = { -1 }, malformed = { it })

    /**
     * Encodes [text] as UTF-8, substituting U+FFFD for each unpaired surrogate.
     * Produces exactly [sizeSubstituting] bytes — identical on every platform.
     */
    fun encodeSubstituting(text: CharSequence): ByteArray {
        val out = ByteArray(sizeSubstituting(text))
        var o = 0
        var i = 0
        val len = text.length
        // per-byte: a character of the text a turn, one to four bytes each
        while (i < len) {
            val ch = text[i]
            val code = ch.code
            when {
                code <= ONE_BYTE_MAX -> out[o++] = code.toByte()
                code <= TWO_BYTE_MAX -> {
                    out[o++] = (TWO_BYTE_LEAD or (code shr CONTINUATION_SHIFT)).toByte()
                    out[o++] = (CONTINUATION_MARKER or (code and CONTINUATION_PAYLOAD_MASK)).toByte()
                }
                ch.isHighSurrogate() && i < len - 1 && text[i + 1].isLowSurrogate() -> {
                    val codePoint =
                        SUPPLEMENTARY_BASE +
                            ((code - Char.MIN_HIGH_SURROGATE.code) shl SURROGATE_SHIFT) +
                            (text[i + 1].code - Char.MIN_LOW_SURROGATE.code)
                    out[o++] = (FOUR_BYTE_LEAD or (codePoint shr FOUR_BYTE_LEAD_SHIFT)).toByte()
                    out[o++] = continuation(codePoint shr SECOND_CONTINUATION_SHIFT)
                    out[o++] = continuation(codePoint shr CONTINUATION_SHIFT)
                    out[o++] = continuation(codePoint)
                    ++i
                }
                ch.isSurrogate() -> {
                    REPLACEMENT.copyInto(out, o)
                    o += THREE_BYTES
                }
                else -> {
                    out[o++] = (THREE_BYTE_LEAD or (code shr SECOND_CONTINUATION_SHIFT)).toByte()
                    out[o++] = continuation(code shr CONTINUATION_SHIFT)
                    out[o++] = continuation(code)
                }
            }
            i++
        }
        return out
    }

    /**
     * Encodes [text] into [out] one byte at a time through [WriteBuffer.writeByte], substituting U+FFFD for each
     * unpaired surrogate, and returns the bytes written. Allocates nothing, whatever [out] is. The room is checked
     * first, so a [text] that does not fit throws [BufferOverflowException] with nothing written.
     */
    fun writeSubstituting(
        out: WriteBuffer,
        text: CharSequence,
    ): Int {
        val size = sizeSubstituting(text)
        out.checkWriteBounds(size)
        var i = 0
        val len = text.length
        while (i < len) {
            val ch = text[i]
            val code = ch.code
            val paired = code > TWO_BYTE_MAX && isHighSurrogateCode(code) && i < len - 1 && isLowSurrogateCode(text[i + 1].code)
            when {
                code <= ONE_BYTE_MAX -> out.writeByte(code.toByte())
                code <= TWO_BYTE_MAX -> {
                    out.writeByte((TWO_BYTE_LEAD or (code shr CONTINUATION_SHIFT)).toByte())
                    out.writeByte(continuation(code))
                }
                paired -> {
                    val codePoint =
                        SUPPLEMENTARY_BASE +
                            ((code - Char.MIN_HIGH_SURROGATE.code) shl SURROGATE_SHIFT) +
                            (text[i + 1].code - Char.MIN_LOW_SURROGATE.code)
                    out.writeByte((FOUR_BYTE_LEAD or (codePoint shr FOUR_BYTE_LEAD_SHIFT)).toByte())
                    out.writeByte(continuation(codePoint shr SECOND_CONTINUATION_SHIFT))
                    out.writeByte(continuation(codePoint shr CONTINUATION_SHIFT))
                    out.writeByte(continuation(codePoint))
                }
                isHighSurrogateCode(code) || isLowSurrogateCode(code) -> {
                    out.writeByte(REPLACEMENT[0])
                    out.writeByte(REPLACEMENT[1])
                    out.writeByte(REPLACEMENT[2])
                }
                else -> {
                    out.writeByte((THREE_BYTE_LEAD or (code shr SECOND_CONTINUATION_SHIFT)).toByte())
                    out.writeByte(continuation(code shr CONTINUATION_SHIFT))
                    out.writeByte(continuation(code))
                }
            }
            i += if (paired) 2 else 1
        }
        return size
    }

    private fun isHighSurrogateCode(code: Int): Boolean = code >= Char.MIN_HIGH_SURROGATE.code && code <= Char.MAX_HIGH_SURROGATE.code

    private fun isLowSurrogateCode(code: Int): Boolean = code >= Char.MIN_LOW_SURROGATE.code && code <= Char.MAX_LOW_SURROGATE.code

    private fun continuation(bits: Int): Byte = (CONTINUATION_MARKER or (bits and CONTINUATION_PAYLOAD_MASK)).toByte()
}

/**
 * One pass over [text]: its [Utf8TextEncoder.sizeSubstituting] byte count and the index of its first
 * unpaired surrogate, if any. The JVM reads [text] a window of chars at a time (a per-char
 * `String.charAt` loop slows down once the process has read any UTF-16 string through it); every other
 * platform reads it in place.
 */
internal expect fun scanUtf8(text: CharSequence): Utf8Scan

/** The result of [scanUtf8]: the substituting size in the low 32 bits, the first unpaired index + 1 above. */
@JvmInline
internal value class Utf8Scan private constructor(
    private val bits: Long,
) {
    /** UTF-8 byte count with each unpaired surrogate as U+FFFD (3 bytes). */
    val substitutingSize: Int get() = bits.toInt()

    inline fun <R> fold(
        wellFormed: (size: Int) -> R,
        malformed: (firstUnpairedIndex: Int) -> R,
    ): R = if (unpairedBits == 0L) wellFormed(substitutingSize) else malformed((unpairedBits - 1).toInt())

    private val unpairedBits: Long get() = bits ushr Int.SIZE_BITS

    companion object {
        fun of(
            size: Int,
            firstUnpairedIndex: Int,
        ): Utf8Scan = Utf8Scan(size.toUInt().toLong() or ((firstUnpairedIndex + 1L) shl Int.SIZE_BITS))
    }
}

/**
 * Scans the [length] chars [charAt] supplies. An unpaired surrogate costs 3 bytes (U+FFFD); its index
 * is reported relative to [indexBase].
 */
@Suppress("MagicNumber") // the UTF-8 sequence lengths and their code point bounds
internal inline fun scanUtf8Chars(
    length: Int,
    indexBase: Int,
    charAt: (Int) -> Char,
): Utf8Scan {
    var count = 0
    var firstUnpaired = -1
    var i = 0
    while (i < length) {
        val ch = charAt(i)
        if (ch.code <= 0x7F) {
            count++
        } else if (ch.code <= 0x7FF) {
            count += 2
        } else if (ch.isHighSurrogate() && i < length - 1 && charAt(i + 1).isLowSurrogate()) {
            count += 4
            ++i
        } else {
            count += 3
            if (firstUnpaired < 0 && ch.isSurrogate()) firstUnpaired = indexBase + i
        }
        i++
    }
    return Utf8Scan.of(count, firstUnpaired)
}
