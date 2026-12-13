package com.ditchoom.buffer.conformance

/**
 * An independent UTF-8 decoder, written straight from the WHATWG Encoding Standard's "UTF-8 decoder" algorithm
 * (https://encoding.spec.whatwg.org/#utf-8-decoder), which is the Unicode standard's "substitution of maximal
 * subparts" (Unicode 15, section 3.9, U+FFFD Substitution of Maximal Subparts). It shares no code with the library:
 * a row pins its expectation by hand and the oracle must agree with the pinned value (checked in the table's own
 * self-test), so a mistake in either shows up.
 */
object Utf8Oracle {
    class Result(
        val text: String,
        /** Offset of the first byte of the first ill-formed subsequence, or -1. */
        val firstMalformed: Int,
        val replacements: Int,
    )

    fun decode(bytes: ByteArray): Result {
        val sb = StringBuilder()
        var cp = 0
        var needed = 0
        var seen = 0
        var lower = LOW
        var upper = HIGH
        var start = 0
        var first = -1
        var replacements = 0

        fun error(at: Int) {
            sb.append('\uFFFD')
            replacements++
            if (first < 0) first = at
        }
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i].toInt() and 0xFF
            if (needed == 0) {
                start = i
                when (b) {
                    in 0x00..0x7F -> sb.append(b.toChar())
                    in 0xC2..0xDF -> {
                        needed = 1
                        cp = b and 0x1F
                    }
                    in 0xE0..0xEF -> {
                        if (b == 0xE0) lower = 0xA0
                        if (b == 0xED) upper = 0x9F
                        needed = 2
                        cp = b and 0xF
                    }
                    in 0xF0..0xF4 -> {
                        if (b == 0xF0) lower = 0x90
                        if (b == 0xF4) upper = 0x8F
                        needed = 3
                        cp = b and 0x7
                    }
                    else -> error(i)
                }
                i++
            } else if (b !in lower..upper) {
                cp = 0
                needed = 0
                seen = 0
                lower = LOW
                upper = HIGH
                error(start)
                // the offending byte is reprocessed as a fresh start
            } else {
                lower = LOW
                upper = HIGH
                cp = (cp shl 6) or (b and 0x3F)
                seen++
                i++
                if (seen == needed) {
                    appendCodePoint(sb, cp)
                    cp = 0
                    needed = 0
                    seen = 0
                }
            }
        }
        if (needed != 0) error(start)
        return Result(sb.toString(), first, replacements)
    }

    fun appendCodePoint(
        sb: StringBuilder,
        cp: Int,
    ) {
        if (cp < 0x10000) {
            sb.append(cp.toChar())
        } else {
            val v = cp - 0x10000
            sb.append((0xD800 + (v shr 10)).toChar())
            sb.append((0xDC00 + (v and 0x3FF)).toChar())
        }
    }

    private const val LOW = 0x80
    private const val HIGH = 0xBF
}
