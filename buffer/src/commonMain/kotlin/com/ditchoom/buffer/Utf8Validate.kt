// UTF-8 is defined in bit patterns (lead-byte ranges, the 0x80/0xC0 continuation test, the E0/ED/F0/F4 boundaries).
@file:Suppress("MagicNumber")
@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

/**
 * Where a UTF-8 validation of a byte range stands: [Valid] (so far, with the bytes of a cut-off
 * sequence carried as state) or [Malformed].
 *
 * Validation never throws and, on the well-formed path, allocates nothing: every [Valid] is one
 * of a fixed set of shared instances.
 */
@InternalBufferApi
sealed interface Utf8Progress {
    /**
     * The range so far is well-formed UTF-8, and ends [pendingBytes] bytes into a sequence whose
     * remaining bytes the next chunk must supply (0 when the range ends on a character boundary).
     * Pass it back as `from` to carry the validation across a chunk boundary.
     */
    class Valid internal constructor(
        internal val kind: Int,
        /** Bytes of the unfinished sequence the range ended with, 0 to 3. */
        val pendingBytes: Int,
    ) : Utf8Progress {
        /** The range ends between characters: the text so far is complete. */
        val isBoundary: Boolean get() = pendingBytes == 0

        override fun toString(): String = "Valid(pendingBytes=$pendingBytes)"

        companion object {
            /** The state before any byte: valid, on a boundary. */
            val Start: Valid = Utf8Machine.state(0, 0)
        }
    }

    /**
     * An ill-formed subsequence starts at [at], relative to the range's first byte. [at] is negative
     * (down to -3) when the sequence began in an earlier chunk, the `from` state's pending bytes.
     */
    class Malformed(
        val at: Int,
    ) : Utf8Progress {
        override fun toString(): String = "Malformed(at=$at)"
    }
}

/** The shared [Utf8Progress.Valid] states and the byte-class tables the validators agree on. */
internal object Utf8Machine {
    // Sequence kinds, by the lead byte that opens them.
    const val NONE = 0
    const val TWO = 1 // C2..DF
    const val THREE = 2 // E1..EC, EE, EF
    const val THREE_E0 = 3 // E0: second byte A0..BF
    const val THREE_ED = 4 // ED: second byte 80..9F (no surrogates)
    const val FOUR = 5 // F1..F3
    const val FOUR_F0 = 6 // F0: second byte 90..BF
    const val FOUR_F4 = 7 // F4: second byte 80..8F (nothing above U+10FFFF)
    private const val KINDS = 8
    private const val ROW = 4 // pending 0..3

    private val states: Array<Utf8Progress.Valid> =
        Array(KINDS * ROW) { Utf8Progress.Valid(it / ROW, it % ROW) }

    /** The shared state of a [kind] sequence with [pending] bytes seen. */
    fun state(
        kind: Int,
        pending: Int,
    ): Utf8Progress.Valid = states[kind * ROW + pending]

    /** Kind of the sequence a lead byte opens; [NONE] for a byte that is not a lead (ASCII included). */
    fun kindOfLead(lead: Int): Int =
        when {
            lead < 0xC2 -> NONE
            lead < 0xE0 -> TWO
            lead == 0xE0 -> THREE_E0
            lead == 0xED -> THREE_ED
            lead < 0xF0 -> THREE
            lead == 0xF0 -> FOUR_F0
            lead == 0xF4 -> FOUR_F4
            lead < 0xF4 -> FOUR
            else -> NONE
        }

    fun totalBytes(kind: Int): Int =
        when (kind) {
            TWO -> 2
            THREE, THREE_E0, THREE_ED -> 3
            else -> 4
        }

    /** Lowest value of the byte after the lead. */
    fun secondLow(kind: Int): Int =
        when (kind) {
            THREE_E0 -> 0xA0
            FOUR_F0 -> 0x90
            else -> 0x80
        }

    /** Highest value of the byte after the lead. */
    fun secondHigh(kind: Int): Int =
        when (kind) {
            THREE_ED -> 0x9F
            FOUR_F4 -> 0x8F
            else -> 0xBF
        }
}

internal const val UTF8_HIGH_BITS: Long = -0x7f7f7f7f7f7f7f80L // 0x8080808080808080
private const val UTF8_TWO_THREES_MASK: Long = 0xC0C0F0C0C0F0L // lead nibble + two continuation bit pairs, twice
private const val UTF8_TWO_THREES: Long = 0x8080E08080E0L
private const val UTF8_WORD = 8
private const val UTF8_BLOCK = 32

/**
 * The validation loop every platform shares. [word] reads the 8 bytes at an index as a little-endian
 * Long (called only with `index + 8 <= end`); [byteAt] reads one byte, 0..255. Both are inlined into
 * the caller, so a platform instantiates the loop over its own cheapest accessor.
 *
 * ASCII runs skip 32 bytes per step (four words OR-ed), then 8, then land on the exact byte from the
 * lowest set high bit; a multibyte sequence is checked by its lead's bounds. A sequence the range
 * cuts off is not an error: it is the returned [Utf8Progress.Valid] state.
 */
@Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount", "NestedBlockDepth")
internal inline fun utf8Validate(
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
    word: (Int) -> Long,
    byteAt: (Int) -> Int,
): Utf8Progress {
    val end = offset + length
    var i = offset
    if (from.pendingBytes != 0) {
        val kind = from.kind
        val total = Utf8Machine.totalBytes(kind)
        var seen = from.pendingBytes
        while (seen < total) {
            if (i == end) return Utf8Machine.state(kind, seen)
            val b = byteAt(i)
            val low = if (seen == 1) Utf8Machine.secondLow(kind) else 0x80
            val high = if (seen == 1) Utf8Machine.secondHigh(kind) else 0xBF
            if (b < low || b > high) return Utf8Progress.Malformed(-from.pendingBytes)
            seen++
            i++
        }
    }
    outer@ while (i < end) {
        var w = 0L
        var avail = 0 // bytes of `w` not yet consumed; the low byte of `w` is byte i
        if (i + UTF8_WORD <= end) {
            w = word(i)
            val high = w and UTF8_HIGH_BITS
            if (high == 0L) {
                i += UTF8_WORD
                while (i + UTF8_BLOCK <= end &&
                    (word(i) or word(i + 8) or word(i + 16) or word(i + 24)) and UTF8_HIGH_BITS == 0L
                ) {
                    i += UTF8_BLOCK
                }
                continue
            }
            val skip = high.countTrailingZeroBits() and 7.inv() // bits up to the first non-ASCII byte
            i += skip ushr 3
            w = w ushr skip
            avail = UTF8_WORD - (skip ushr 3)
            // Whole sequences inside the word in hand are checked without another load.
            while (avail > 0) {
                val lead = (w and 0xFF).toInt()
                if (lead < 0x80) {
                    i++
                    w = w ushr 8
                    avail--
                    continue
                }
                // Runs of three-byte text (CJK): a lead of E1..EC/EE/EF with two continuations is
                // well-formed whatever follows, so two such sequences are one masked compare each.
                if (avail >= 6 &&
                    (w and UTF8_TWO_THREES_MASK) == UTF8_TWO_THREES &&
                    lead != 0xE0 && lead != 0xED
                ) {
                    val lead2 = (w ushr 24).toInt() and 0xFF
                    if (lead2 != 0xE0 && lead2 != 0xED) {
                        i += 6
                        w = w ushr 48
                        avail -= 6
                        continue
                    }
                }
                val total: Int
                var low = 0x80
                var upper = 0xBF
                when {
                    lead < 0xC2 -> return Utf8Progress.Malformed(i - offset)
                    lead < 0xE0 -> total = 2
                    lead < 0xF0 -> {
                        total = 3
                        if (lead == 0xE0) low = 0xA0
                        if (lead == 0xED) upper = 0x9F
                    }
                    lead < 0xF5 -> {
                        total = 4
                        if (lead == 0xF0) low = 0x90
                        if (lead == 0xF4) upper = 0x8F
                    }
                    else -> return Utf8Progress.Malformed(i - offset)
                }
                if (avail < total) {
                    // The sequence runs past this word: reload at its lead, where a whole word fits.
                    if (i + UTF8_WORD <= end) continue@outer
                    break
                }
                val b1 = (w ushr 8).toInt() and 0xFF
                if (b1 < low || b1 > upper) return Utf8Progress.Malformed(i - offset)
                if (total > 2) {
                    if ((w ushr 16).toInt() and 0xC0 != 0x80) return Utf8Progress.Malformed(i - offset)
                    if (total > 3 && (w ushr 24).toInt() and 0xC0 != 0x80) return Utf8Progress.Malformed(i - offset)
                }
                i += total
                w = w ushr (total shl 3)
                avail -= total
            }
            if (avail == 0) continue
        }
        // A sequence that runs past the word, or the last few bytes of the range: byte by byte.
        val lead = byteAt(i)
        if (lead < 0x80) {
            i++
            continue
        }
        val total: Int
        var low = 0x80
        var upper = 0xBF
        when {
            lead < 0xC2 -> return Utf8Progress.Malformed(i - offset)
            lead < 0xE0 -> total = 2
            lead < 0xF0 -> {
                total = 3
                if (lead == 0xE0) low = 0xA0
                if (lead == 0xED) upper = 0x9F
            }
            lead < 0xF5 -> {
                total = 4
                if (lead == 0xF0) low = 0x90
                if (lead == 0xF4) upper = 0x8F
            }
            else -> return Utf8Progress.Malformed(i - offset)
        }
        var j = i + 1
        var seen = 1
        while (seen < total) {
            if (j == end) return Utf8Machine.state(Utf8Machine.kindOfLead(lead), seen)
            val b = byteAt(j)
            if (b < low || b > upper) return Utf8Progress.Malformed(i - offset)
            low = 0x80
            upper = 0xBF
            seen++
            j++
        }
        i = j
    }
    return Utf8Machine.state(0, 0)
}

/** [raw], read from a buffer of byte order [order], as the little-endian Long the loop expects. */
internal fun littleEndian(
    raw: Long,
    order: ByteOrder,
): Long = if (order == ByteOrder.LITTLE_ENDIAN) raw else raw.reverseBytes()

/**
 * Validates the absolute range `[offset, offset + length)` of this buffer as UTF-8, resuming from
 * [from] (the result of the previous chunk; [Utf8Progress.Valid.Start] for a first or only chunk). Does
 * not change [ReadBuffer.position] and allocates nothing for a well-formed range.
 *
 * The same WHATWG maximal-subpart rule as `readText`: a [Utf8Progress.Malformed.at] is the start of the
 * first ill-formed subsequence. Heap and direct buffers run word-at-a-time with no staging copy; Apple
 * and Linux native memory runs one native pass.
 */
@InternalBufferApi
fun ReadBuffer.validateUtf8(
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid = Utf8Progress.Valid.Start,
): Utf8Progress {
    requireRange(offset, length)
    return validateUtf8Platform(offset, length, from)
}

/** The shared loop over any buffer's own accessors; platforms call it when they have nothing faster. */
internal fun ReadBuffer.validateUtf8Common(
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress {
    val order = byteOrder
    return utf8Validate(
        offset,
        length,
        from,
        word = { littleEndian(getLongUnchecked(it), order) },
        byteAt = { getUnchecked(it).toInt() and 0xFF },
    )
}

internal expect fun ReadBuffer.validateUtf8Platform(
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress

/** Bytes at the end of `[offset, offset + length)` that open a sequence the range cuts off (0 to 3). */
internal inline fun utf8IncompleteTail(
    offset: Int,
    length: Int,
    byteAt: (Int) -> Int,
): Int {
    val end = offset + length
    var back = 1
    while (back <= 3 && back <= length) {
        val b = byteAt(end - back)
        if (b and 0xC0 != 0x80) {
            val kind = Utf8Machine.kindOfLead(b)
            return if (kind != Utf8Machine.NONE && Utf8Machine.totalBytes(kind) > back) back else 0
        }
        back++
    }
    return 0
}
