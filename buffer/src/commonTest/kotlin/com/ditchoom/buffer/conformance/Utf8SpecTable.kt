package com.ditchoom.buffer.conformance

import com.ditchoom.buffer.DecodedText
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.readBytes
import com.ditchoom.buffer.readText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * RFC 3629 (UTF-8) and the Unicode Standard 15, section 3.9 ("U+FFFD Substitution of Maximal Subparts", Tables 3-7
 * to 3-11), against the public text API: [Utf8.Lenient] is the substituting decoder, [Utf8.Strict] and [Utf8.Checked]
 * the rejecting ones. Every decode row is also run through `StreamingStringDecoder` at every split.
 */
class Utf8SpecTable {
    private val ledger =
        linkedMapOf(
            "enc-1" to "RFC 3629 s3: 1-byte form, U+0000 and U+007F",
            "enc-2" to "RFC 3629 s3: 2-byte form, U+0080 and U+07FF",
            "enc-3" to "RFC 3629 s3: 3-byte form, U+0800 and U+FFFF, and the edges around the surrogate gap",
            "enc-4" to "RFC 3629 s3: 4-byte form, U+10000 and U+10FFFF",
            "overlong-2" to "RFC 3629 s3: 2-byte overlongs (C0, C1 leads)",
            "overlong-3" to "RFC 3629 s3: 3-byte overlongs (E0 followed by 80..9F)",
            "overlong-4" to "RFC 3629 s3: 4-byte overlongs (F0 followed by 80..8F)",
            "surrogate-cesu" to "RFC 3629 s3: U+D800..U+DFFF encoded in UTF-8 are ill-formed (CESU-8 pairs too)",
            "above-10ffff" to "RFC 3629 s3: code points above U+10FFFF (F4 90.., F5..F7 leads)",
            "truncated-end" to "a multi-byte sequence cut off at the end of input",
            "truncated-mid" to "a multi-byte sequence cut off in the middle of input",
            "stray-continuation" to "a continuation byte with no lead",
            "bom" to "RFC 3629 s6: the byte order mark is U+FEFF in UTF-8 and is not stripped by the decoder",
            "unicode-3-8" to "Unicode 15 s3.9, Tables 3-8 to 3-11: the standard's own substitution examples",
            "replacement-count" to "exact U+FFFD count per the maximal-subpart rule, in each family of ill-formed input",
            "strict-vs-lenient" to "Strict/Checked reject exactly what Lenient substitutes, atomically, at the first ill-formed offset",
            "encode-lone-surrogates" to "what we emit for an unpaired UTF-16 surrogate in a Kotlin string (U+FFFD, three bytes)",
            "exhaustive" to "every short sequence over a boundary alphabet agrees with the independent oracle",
            "windows" to "decoding across read-window and slice (segment) boundaries, every split",
            "streaming" to "StreamingStringDecoder at every split of a corpus of all encoded lengths",
            "size" to "size(text) is the exact encoded length for every row",
        )
    private val table = ConformanceTable("utf8-spec", "RFC 3629; Unicode 15 section 3.9", ledger)
    private val cases = mutableListOf<Triple<String, ByteArray, Pair<String, Int>>>()

    private fun dec(
        clause: String,
        id: String,
        hex: String,
        expected: String,
        malformedAt: Int,
    ) {
        val bytes = hexBytes(hex)
        cases += Triple(id, bytes, expected to malformedAt)
        table.row(id, clause, "decode $hex", {
            checkDecodeEverywhere(bytes, expected, malformedAt)
            checkStreamingEverySplit(bytes, expected, malformedAt)
        })
    }

    private fun enc(
        clause: String,
        id: String,
        text: String,
        hex: String,
        unpairedAt: Int = -1,
    ) {
        val bytes = hexBytes(hex)
        table.row(id, clause, "encode $hex", { checkEncode(text, bytes, unpairedAt) })
    }

    private fun both(
        clause: String,
        id: String,
        text: String,
        hex: String,
    ) {
        dec(clause, "$id-decode", hex, text, -1)
        enc(clause, "$id-encode", text, hex)
    }

    init {
        // all encoding lengths, both edges of each
        both("enc-1", "u0000", "\u0000", "00")
        both("enc-1", "u007f", "\u007F", "7F")
        both("enc-2", "u0080", "\u0080", "C2 80")
        both("enc-2", "u07ff", "\u07FF", "DF BF")
        both("enc-3", "u0800", "\u0800", "E0 A0 80")
        both("enc-3", "ud7ff", "\uD7FF", "ED 9F BF")
        both("enc-3", "ue000", "\uE000", "EE 80 80")
        both("enc-3", "uffff", "\uFFFF", "EF BF BF")
        both("enc-3", "ufffd", "\uFFFD", "EF BF BD")
        both("enc-4", "u10000", codePoint(0x10000), "F0 90 80 80")
        both("enc-4", "u10ffff", codePoint(0x10FFFF), "F4 8F BF BF")
        both("enc-4", "u1f600", codePoint(0x1F600), "F0 9F 98 80")

        // overlongs: every byte of an overlong is replaced on its own (C0/C1 never start anything; E0/F0 constrain byte 2)
        dec("overlong-2", "overlong-c0-80", "C0 80", fffd(2), 0)
        dec("overlong-2", "overlong-c0-af", "C0 AF", fffd(2), 0)
        dec("overlong-2", "overlong-c1-80", "C1 80", fffd(2), 0)
        dec("overlong-2", "overlong-c1-bf", "C1 BF", fffd(2), 0)
        dec("overlong-2", "overlong-after-text", "41 C0 80 42", "A" + fffd(2) + "B", 1)
        dec("overlong-3", "overlong-e0-80-80", "E0 80 80", fffd(3), 0)
        dec("overlong-3", "overlong-e0-9f-bf", "E0 9F BF", fffd(3), 0)
        dec("overlong-3", "overlong-e0-a0-80-is-valid", "E0 A0 80", "\u0800", -1)
        dec("overlong-4", "overlong-f0-80-80-80", "F0 80 80 80", fffd(4), 0)
        dec("overlong-4", "overlong-f0-8f-bf-bf", "F0 8F BF BF", fffd(4), 0)
        dec("overlong-4", "overlong-f0-90-80-80-is-valid", "F0 90 80 80", codePoint(0x10000), -1)

        // surrogates in UTF-8
        dec("surrogate-cesu", "cesu-d800", "ED A0 80", fffd(3), 0)
        dec("surrogate-cesu", "cesu-dbff", "ED AF BF", fffd(3), 0)
        dec("surrogate-cesu", "cesu-dc00", "ED B0 80", fffd(3), 0)
        dec("surrogate-cesu", "cesu-dfff", "ED BF BF", fffd(3), 0)
        dec("surrogate-cesu", "cesu-pair-d83d-de00", "ED A0 BD ED B8 80", fffd(6), 0)
        dec("surrogate-cesu", "cesu-pair-after-text", "41 ED A0 BD ED B8 80 42", "A" + fffd(6) + "B", 1)

        // above U+10FFFF
        dec("above-10ffff", "above-110000", "F4 90 80 80", fffd(4), 0)
        dec("above-10ffff", "above-1fffff", "F7 BF BF BF", fffd(4), 0)
        dec("above-10ffff", "above-f5", "F5 80 80 80", fffd(4), 0)
        dec("above-10ffff", "above-f4-bf", "F4 BF 80 80", fffd(4), 0)
        dec("above-10ffff", "above-then-text", "F4 90 80 80 41", fffd(4) + "A", 0)

        // truncated at the end: one replacement for the whole valid prefix
        dec("truncated-end", "trunc-end-c3", "41 C3", "A" + fffd(1), 1)
        dec("truncated-end", "trunc-end-e2", "41 E2", "A" + fffd(1), 1)
        dec("truncated-end", "trunc-end-e2-82", "41 E2 82", "A" + fffd(1), 1)
        dec("truncated-end", "trunc-end-f0", "41 F0", "A" + fffd(1), 1)
        dec("truncated-end", "trunc-end-f0-9f", "41 F0 9F", "A" + fffd(1), 1)
        dec("truncated-end", "trunc-end-f0-9f-98", "41 F0 9F 98", "A" + fffd(1), 1)
        dec("truncated-end", "trunc-end-f4-8f-bf", "F4 8F BF", fffd(1), 0)
        dec("truncated-end", "trunc-end-ed-9f", "ED 9F", fffd(1), 0)
        dec("truncated-end", "trunc-end-ed-a0", "ED A0", fffd(2), 0)
        dec("truncated-end", "trunc-end-e0-a0", "E0 A0", fffd(1), 0)
        dec("truncated-end", "trunc-end-e0-9f", "E0 9F", fffd(2), 0)

        // truncated in the middle: resumes on the byte that broke the sequence
        dec("truncated-mid", "trunc-mid-c3-ascii", "C3 41", fffd(1) + "A", 0)
        dec("truncated-mid", "trunc-mid-e2-ascii", "E2 41", fffd(1) + "A", 0)
        dec("truncated-mid", "trunc-mid-e2-82-ascii", "E2 82 41", fffd(1) + "A", 0)
        dec("truncated-mid", "trunc-mid-f0-9f-ascii", "F0 9F 41", fffd(1) + "A", 0)
        dec("truncated-mid", "trunc-mid-f0-9f-98-ascii", "F0 9F 98 41", fffd(1) + "A", 0)
        dec("truncated-mid", "trunc-mid-lead-lead", "E2 E2 82 AC", fffd(1) + "\u20AC", 0)
        dec("truncated-mid", "trunc-mid-lead-valid-2byte", "E2 C3 A9", fffd(1) + "\u00E9", 0)
        dec("truncated-mid", "trunc-mid-f0-then-f0", "F0 9F F0 9F 98 80", fffd(1) + codePoint(0x1F600), 0)
        dec("truncated-mid", "trunc-mid-after-valid", "C3 A9 E2 82 41", "\u00E9" + fffd(1) + "A", 2)

        // stray continuation bytes
        dec("stray-continuation", "stray-first", "80 41", fffd(1) + "A", 0)
        dec("stray-continuation", "stray-after-ascii", "41 BF", "A" + fffd(1), 1)
        dec("stray-continuation", "stray-after-complete", "C3 A9 A9", "\u00E9" + fffd(1), 2)
        dec("stray-continuation", "stray-after-complete-4", "F0 9F 98 80 80", codePoint(0x1F600) + fffd(1), 4)
        dec("stray-continuation", "stray-run", "80 80 80 80", fffd(4), 0)

        // BOM: a decoder following RFC 3629 s6 leaves the BOM as U+FEFF (it may be ZWNBSP); strict accepts it
        dec("bom", "bom-leading", "EF BB BF 41", "\uFEFFA", -1)
        dec("bom", "bom-alone", "EF BB BF", "\uFEFF", -1)
        dec("bom", "bom-mid-text", "41 EF BB BF 42", "A\uFEFFB", -1)
        dec("bom", "bom-truncated", "EF BB", fffd(1), 0)
        dec("bom", "bom-twice", "EF BB BF EF BB BF", "\uFEFF\uFEFF", -1)
        both("bom", "bom-roundtrip", "\uFEFF", "EF BB BF")
        enc("bom", "bom-not-prepended", "A", "41")
        dec("bom", "bom-utf16-bytes-are-not-utf8", "FF FE 41 00", fffd(2) + "A\u0000", 0)

        // Unicode 15 Tables 3-8 .. 3-11
        dec(
            "unicode-3-8",
            "unicode-table-3-8",
            "61 F1 80 80 E1 80 C2 62 80 63 80 BF 64",
            "a" + fffd(3) + "b" + fffd(1) + "c" + fffd(2) + "d",
            1,
        )
        dec("unicode-3-8", "unicode-table-3-9", "C0 AF E0 80 BF F0 81 82 41", fffd(8) + "A", 0)
        dec("unicode-3-8", "unicode-table-3-10", "ED A0 80 ED BF BF ED AF 41", fffd(8) + "A", 0)
        dec("unicode-3-8", "unicode-table-3-11", "E1 80 E2 F0 91 92 F1 BF 41", fffd(4) + "A", 0)

        // replacement counts, one family each
        dec("replacement-count", "count-valid-prefix-3", "E1 80 41", fffd(1) + "A", 0)
        dec("replacement-count", "count-valid-prefix-4a", "F1 80 80 41", fffd(1) + "A", 0)
        dec("replacement-count", "count-valid-prefix-4b", "F1 80 41", fffd(1) + "A", 0)
        dec("replacement-count", "count-e0-then-a0", "E0 A0 41", fffd(1) + "A", 0)
        dec("replacement-count", "count-f0-then-90", "F0 90 80 41", fffd(1) + "A", 0)
        dec("replacement-count", "count-f4-then-8f", "F4 8F BF 41", fffd(1) + "A", 0)
        dec("replacement-count", "count-ed-then-9f", "ED 9F 41", fffd(1) + "A", 0)
        dec("replacement-count", "count-two-adjacent-truncations", "E2 82 E2 82", fffd(2), 0)
        dec("replacement-count", "count-invalid-lead-f5", "F5 80 80", fffd(3), 0)
        dec("replacement-count", "count-invalid-lead-ff-run", "FF FF FF", fffd(3), 0)
        dec("replacement-count", "count-truncated-then-c0", "E2 82 C0", fffd(2), 0)

        // strict vs lenient, offsets of the first ill-formed subsequence
        dec("strict-vs-lenient", "offset-after-multibyte", "C3 A9 E2 82 AC FF", "\u00E9\u20AC" + fffd(1), 5)
        dec("strict-vs-lenient", "offset-of-truncated-lead", "41 42 E2 82", "AB" + fffd(1), 2)
        dec("strict-vs-lenient", "offset-first-of-two-errors", "41 80 42 FF", "A" + fffd(1) + "B" + fffd(1), 1)
        dec("strict-vs-lenient", "offset-ed-a0", "C3 A9 ED A0 80", "\u00E9" + fffd(3), 2)
        table.row("strict-checked-agree-on-empty", "strict-vs-lenient", "an empty window is well-formed", {
            forEachReadBuffer(ByteArray(0)) { label, b ->
                assertEquals("", b.readText(0, Utf8.Strict), label)
                assertEquals(DecodedText.Text(""), b.readText(0, Utf8.Checked), label)
                assertEquals("", b.readText(0, Utf8.Lenient), label)
            }
        })

        // lone surrogates from Kotlin strings: what we emit
        val hi = unit(0xD800)
        val lo = unit(0xDC00)
        enc("encode-lone-surrogates", "lone-high", hi, "EF BF BD", 0)
        enc("encode-lone-surrogates", "lone-low", lo, "EF BF BD", 0)
        enc("encode-lone-surrogates", "lone-high-last", "A$hi", "41 EF BF BD", 1)
        enc("encode-lone-surrogates", "lone-high-then-ascii", "${hi}A", "EF BF BD 41", 0)
        enc("encode-lone-surrogates", "lone-low-then-ascii", "A${lo}B", "41 EF BF BD 42", 1)
        enc("encode-lone-surrogates", "swapped-pair", lo + hi, "EF BF BD EF BF BD", 0)
        enc("encode-lone-surrogates", "high-high-low", hi + hi + lo, "EF BF BD F0 90 80 80", 0)
        enc("encode-lone-surrogates", "high-low-low", hi + lo + lo, "F0 90 80 80 EF BF BD", 2)
        enc(
            "encode-lone-surrogates",
            "all-surrogate-edges",
            unit(0xDBFF) + unit(0xDFFF) + unit(0xD7FF) + unit(0xE000),
            "F4 8F BF BF ED 9F BF EE 80 80",
        )
        enc("encode-lone-surrogates", "lone-dbff", unit(0xDBFF), "EF BF BD", 0)
        enc("encode-lone-surrogates", "lone-dfff", unit(0xDFFF), "EF BF BD", 0)
        enc("encode-lone-surrogates", "lone-d7ff-is-not-a-surrogate", unit(0xD7FF), "ED 9F BF")
        enc("encode-lone-surrogates", "lone-e000-is-not-a-surrogate", unit(0xE000), "EE 80 80")
        enc(
            "encode-lone-surrogates",
            "mixed-valid-and-lone",
            "\u00E9${hi}\u20AC${codePoint(0x1F600)}$lo",
            "C3 A9 EF BF BD E2 82 AC F0 9F 98 80 EF BF BD",
            1,
        )

        // sizes
        table.row("size-all-boundaries", "size", "size(text) is exact for each boundary code point and for the empty text", {
            for (cp in intArrayOf(0, 0x7F, 0x80, 0x7FF, 0x800, 0xD7FF, 0xE000, 0xFFFF, 0x10000, 0x10FFFF)) {
                val text = codePoint(cp)
                val expectedSize =
                    if (cp < 0x80) {
                        1
                    } else if (cp < 0x800) {
                        2
                    } else if (cp < 0x10000) {
                        3
                    } else {
                        4
                    }
                assertEquals(expectedSize, Utf8.Lenient.size(text), "size of U+${cp.toString(16)}")
            }
            assertEquals(0, Utf8.Lenient.size(""))
        })

        // exhaustive short sequences over a boundary alphabet against the oracle
        table.row("exhaustive-3", "exhaustive", "every sequence of up to 3 bytes over 25 boundary bytes", {
            val alphabet =
                intArrayOf(
                    0x00,
                    0x41,
                    0x7F,
                    0x80,
                    0x8F,
                    0x90,
                    0x9F,
                    0xA0,
                    0xBF,
                    0xC0,
                    0xC1,
                    0xC2,
                    0xDF,
                    0xE0,
                    0xE1,
                    0xEC,
                    0xED,
                    0xEE,
                    0xEF,
                    0xF0,
                    0xF1,
                    0xF3,
                    0xF4,
                    0xF5,
                    0xFF,
                )
            exhaustive(alphabet, 3)
        })
        table.row("exhaustive-4", "exhaustive", "every sequence of up to 4 bytes over 9 boundary bytes", {
            exhaustive(intArrayOf(0x41, 0x80, 0x8F, 0x90, 0xBF, 0xE0, 0xED, 0xF0, 0xF4), 4)
        })

        // windows
        val composite = hexBytes("41 C2 80 DF BF E0 A0 80 ED 9F BF EE 80 80 EF BF BF F0 90 80 80 F4 8F BF BF 42")
        val bad = hexBytes("41 C3 28 ED A0 80 F4 90 80 80 E2 82 C3 A9 80 F0 9F 98 FF 42 E1 80")
        table.row("windows-well-formed", "windows", "every two-way split of a corpus holding every length, read as windows and as slices", {
            checkWindows(composite)
        })
        table.row("windows-ill-formed", "windows", "every two-way split of an ill-formed corpus, read as windows and as slices", {
            checkWindows(bad)
        })
        table.row("windows-three-way", "windows", "every three-way split of the well-formed corpus", {
            checkThreeWay(composite)
        })
        table.row("streaming-well-formed", "streaming", "corpus of every encoded length at every split", {
            val expected = Utf8Oracle.decode(composite).text
            checkStreamingEverySplit(composite, expected, -1)
        })
        table.row("streaming-ill-formed", "streaming", "ill-formed corpus at every split", {
            val o = Utf8Oracle.decode(bad)
            checkStreamingEverySplit(bad, o.text, o.firstMalformed)
        })
    }

    private fun exhaustive(
        alphabet: IntArray,
        maxLen: Int,
    ) {
        val failures = mutableListOf<String>()
        val buf = ByteArray(maxLen)

        fun check(len: Int) {
            val data = buf.copyOf(len)
            val o = Utf8Oracle.decode(data)
            val buffer = readBufferOf(data)
            val lenient = buffer.readText(len, Utf8.Lenient)
            if (lenient !=
                o.text
            ) {
                failures +=
                    "lenient ${data.joinToString(
                        " ",
                    ) {
                        (it.toInt() and 0xFF).toString(
                            16,
                        )
                    }}: got ${lenient.map { it.code.toString(16) }} want ${o.text.map { it.code.toString(16) }}"
            }
            buffer.position(0)
            val checked = buffer.readText(len, Utf8.Checked)
            val want = if (o.firstMalformed < 0) DecodedText.Text(o.text) else DecodedText.Malformed(o.firstMalformed)
            if (checked !=
                want
            ) {
                failures += "checked ${data.joinToString(" ") { (it.toInt() and 0xFF).toString(16) }}: got $checked want $want"
            }
        }

        fun recurse(depth: Int) {
            check(depth)
            if (depth == maxLen) return
            for (b in alphabet) {
                buf[depth] = b.toByte()
                recurse(depth + 1)
            }
        }
        recurse(0)
        if (failures.isNotEmpty()) {
            throw AssertionError(
                "${failures.size} disagreements with the oracle, first: " + failures.take(8).joinToString("; "),
            )
        }
    }

    private fun checkWindows(data: ByteArray) {
        val n = data.size
        for (k in 0..n) {
            val first = data.copyOfRange(0, k)
            val second = data.copyOfRange(k, n)
            val want1 = Utf8Oracle.decode(first)
            val want2 = Utf8Oracle.decode(second)
            // sequential windows of one buffer
            forEachReadBuffer(data) { label, buffer ->
                assertEquals(want1.text, buffer.readText(k, Utf8.Lenient), "window 1 split $k [$label]")
                assertEquals(k, buffer.position(), "window 1 position split $k [$label]")
                assertEquals(want2.text, buffer.readText(n - k, Utf8.Lenient), "window 2 split $k [$label]")
                buffer.position(k)
                if (want2.firstMalformed < 0) {
                    assertEquals(want2.text, buffer.readText(n - k, Utf8.Strict), "strict window 2 split $k [$label]")
                } else {
                    assertEquals(
                        DecodedText.Malformed(want2.firstMalformed),
                        buffer.readText(n - k, Utf8.Checked),
                        "checked window 2 split $k [$label]",
                    )
                    assertEquals(k, buffer.position(), "rejection leaves window 2 unread, split $k [$label]")
                }
            }
            // independent segments (slices)
            forEachReadBuffer(data) { label, buffer ->
                val s1 = buffer.readBytes(k)
                val s2 = buffer.readBytes(n - k)
                assertEquals(want1.text, s1.readText(k, Utf8.Lenient), "segment 1 split $k [$label]")
                assertEquals(want2.text, s2.readText(n - k, Utf8.Lenient), "segment 2 split $k [$label]")
            }
        }
    }

    private fun checkThreeWay(data: ByteArray) {
        val n = data.size
        for (a in 0..n) {
            for (b in a..n) {
                val want =
                    Utf8Oracle.decode(data.copyOfRange(0, a)).text + Utf8Oracle.decode(data.copyOfRange(a, b)).text +
                        Utf8Oracle.decode(data.copyOfRange(b, n)).text
                val buffer = readBufferOf(data)
                val got = buffer.readText(a, Utf8.Lenient) + buffer.readText(b - a, Utf8.Lenient) + buffer.readText(n - b, Utf8.Lenient)
                assertEquals(want, got, "three-way split at $a, $b")
            }
        }
    }

    @Test
    fun ledgerIsComplete() {
        table.verifyLedger()
    }

    @Test
    fun everyRowHolds() {
        table.runAll()
    }

    @Test
    fun oracleAgreesWithEveryPinnedRow() {
        for ((id, bytes, want) in cases) {
            val o = Utf8Oracle.decode(bytes)
            assertEquals(want.first, o.text, "oracle vs pinned text, $id")
            assertEquals(want.second, o.firstMalformed, "oracle vs pinned offset, $id")
        }
    }
}
