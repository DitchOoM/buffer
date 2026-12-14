package com.ditchoom.buffer.conformance

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * Markus Kuhn's "UTF-8 decoder capability and stress test" (UTF-8-test.txt, 2015-08-28, CC BY 4.0,
 * https://www.cl.cam.ac.uk/~mgk/ucs/examples/UTF-8-test.txt), one row per numbered section. The byte sequences are
 * transcribed here from the section definitions, not vendored: the file is not fetchable by automated clients (the
 * host answers 403), and a transcription as hex rows is what the harness needs anyway. Attribution: (c) Markus Kuhn.
 *
 * The expectations are the Unicode "maximal subpart" substitution counts, pinned by hand per row and cross-checked
 * against [Utf8Oracle] by [oracleAgreesWithEveryPinnedRow]. Kuhn's file asks a lenient decoder to emit one U+FFFD per
 * ill-formed byte for most sections; the maximal-subpart rule agrees except where a valid prefix is truncated (3.3.6
 * to 3.3.9 style), which is one replacement for the whole prefix. Each row says its own count.
 */
class Utf8KuhnTable {
    private class Case(
        val clause: String,
        val bytes: ByteArray,
        val expected: String,
        val malformedAt: Int,
    )

    private val cases = mutableListOf<Case>()

    private val table: ConformanceTable by lazy { build() }

    private fun build(): ConformanceTable {
        val ledger = linkedMapOf<String, String>()

        fun clause(
            key: String,
            title: String,
        ) {
            ledger[key] = title
        }
        clause("1", "Some correct UTF-8 text")
        clause("2.1.1", "first sequence of 1 byte: U+0000")
        clause("2.1.2", "first sequence of 2 bytes: U+0080")
        clause("2.1.3", "first sequence of 3 bytes: U+0800")
        clause("2.1.4", "first sequence of 4 bytes: U+10000")
        clause("2.1.5", "first sequence of 5 bytes: U+200000")
        clause("2.1.6", "first sequence of 6 bytes: U+4000000")
        clause("2.2.1", "last sequence of 1 byte: U+007F")
        clause("2.2.2", "last sequence of 2 bytes: U+07FF")
        clause("2.2.3", "last sequence of 3 bytes: U+FFFF")
        clause("2.2.4", "last sequence of 4 bytes: U+1FFFFF")
        clause("2.2.5", "last sequence of 5 bytes: U+3FFFFFF")
        clause("2.2.6", "last sequence of 6 bytes: U+7FFFFFFF")
        clause("2.3.1", "U+D7FF")
        clause("2.3.2", "U+E000")
        clause("2.3.3", "U+FFFD")
        clause("2.3.4", "U+10FFFF")
        clause("2.3.5", "U+110000")
        for (i in 1..9) clause("3.1.$i", "unexpected continuation bytes, case $i")
        for (i in 1..5) clause("3.2.$i", "lonely start characters, case $i")
        for (i in 1..10) clause("3.3.$i", "last continuation byte missing, case $i")
        clause("3.4", "concatenation of incomplete sequences")
        for (i in 1..3) clause("3.5.$i", "impossible bytes, case $i")
        for (i in 1..5) clause("4.1.$i", "overlong ASCII slash, case $i")
        for (i in 1..5) clause("4.2.$i", "maximum overlong, case $i")
        for (i in 1..5) clause("4.3.$i", "overlong NUL, case $i")
        for (i in 1..7) clause("5.1.$i", "single UTF-16 surrogate, case $i")
        for (i in 1..8) clause("5.2.$i", "paired UTF-16 surrogates, case $i")
        clause("5.3.1", "noncharacter U+FFFE")
        clause("5.3.2", "noncharacter U+FFFF")
        clause("5.3.3", "noncharacters U+FDD0..U+FDEF")
        clause("5.3.4", "noncharacters U+nFFFE/U+nFFFF, n = 1..10")
        val t = ConformanceTable("utf8-kuhn", "Markus Kuhn, UTF-8-test.txt (2015-08-28)", ledger)

        fun row(
            clause: String,
            hex: String,
            expected: String,
            malformedAt: Int,
        ) {
            val bytes = hexBytes(hex)
            cases += Case(clause, bytes, expected, malformedAt)
            t.row("kuhn-$clause", clause, "${ledger[clause]}", {
                checkDecodeEverywhere(bytes, expected, malformedAt)
                checkStreamingEverySplit(bytes, expected, malformedAt)
            })
        }

        // 1. Kuhn's Greek "kosme"
        row("1", "CE BA E1 BD B9 CF 83 CE BC CE B5", "\u03BA\u1F79\u03C3\u03BC\u03B5", -1)

        // 2.1 first possible sequence of each length. Lengths 5 and 6 are not UTF-8 any more (RFC 3629 removed them):
        // every byte of such a sequence is one replacement, F8..FD being invalid lead bytes.
        row("2.1.1", "00", "\u0000", -1)
        row("2.1.2", "C2 80", "\u0080", -1)
        row("2.1.3", "E0 A0 80", "\u0800", -1)
        row("2.1.4", "F0 90 80 80", codePoint(0x10000), -1)
        row("2.1.5", "F8 88 80 80 80", fffd(5), 0)
        row("2.1.6", "FC 84 80 80 80 80", fffd(6), 0)

        // 2.2 last possible sequence of each length
        row("2.2.1", "7F", "\u007F", -1)
        row("2.2.2", "DF BF", "\u07FF", -1)
        row("2.2.3", "EF BF BF", "\uFFFF", -1)
        row("2.2.4", "F7 BF BF BF", fffd(4), 0)
        row("2.2.5", "FB BF BF BF BF", fffd(5), 0)
        row("2.2.6", "FD BF BF BF BF BF", fffd(6), 0)

        // 2.3 other boundaries
        row("2.3.1", "ED 9F BF", "\uD7FF", -1)
        row("2.3.2", "EE 80 80", "\uE000", -1)
        row("2.3.3", "EF BF BD", "\uFFFD", -1) // a well-formed U+FFFD: strict accepts it
        row("2.3.4", "F4 8F BF BF", codePoint(0x10FFFF), -1)
        row("2.3.5", "F4 90 80 80", fffd(4), 0) // F4 caps its first continuation at 8F: all four bytes are replaced

        // 3.1 unexpected continuation bytes: one replacement each, never merged
        row("3.1.1", "80", fffd(1), 0)
        row("3.1.2", "BF", fffd(1), 0)
        row("3.1.3", "80 BF", fffd(2), 0)
        row("3.1.4", "80 BF 80", fffd(3), 0)
        row("3.1.5", "80 BF 80 BF", fffd(4), 0)
        row("3.1.6", "80 BF 80 BF 80", fffd(5), 0)
        row("3.1.7", "80 BF 80 BF 80 BF", fffd(6), 0)
        row("3.1.8", "80 BF 80 BF 80 BF 80", fffd(7), 0)
        row("3.1.9", (0x80..0xBF).joinToString(" ") { it.toString(16) }, fffd(64), 0)

        // 3.2 lonely start characters, each followed by a space (so the lead is a complete maximal subpart of its own)
        fun lonely(
            range: IntRange,
            followed: String = " ",
        ) = range.joinToString(" ") { it.toString(16) + " 20" } to range.joinToString("") { fffd(1) + followed }
        lonely(0xC0..0xDF).let { row("3.2.1", it.first, it.second, 0) }
        lonely(0xE0..0xEF).let { row("3.2.2", it.first, it.second, 0) }
        lonely(0xF0..0xF7).let { row("3.2.3", it.first, it.second, 0) }
        lonely(0xF8..0xFB).let { row("3.2.4", it.first, it.second, 0) }
        lonely(0xFC..0xFD).let { row("3.2.5", it.first, it.second, 0) }

        // 3.3 last continuation byte missing. A truncated valid prefix is ONE replacement; a prefix of an invalid
        // lead or an overlong/surrogate-start is one replacement per byte.
        row("3.3.1", "C0", fffd(1), 0)
        row("3.3.2", "E0 80", fffd(2), 0)
        row("3.3.3", "F0 80 80", fffd(3), 0)
        row("3.3.4", "F8 80 80 80", fffd(4), 0)
        row("3.3.5", "FC 80 80 80 80", fffd(5), 0)
        row("3.3.6", "DF", fffd(1), 0)
        row("3.3.7", "EF BF", fffd(1), 0)
        row("3.3.8", "F7 BF BF", fffd(3), 0)
        row("3.3.9", "FB BF BF BF", fffd(4), 0)
        row("3.3.10", "FD BF BF BF BF", fffd(5), 0)
        row(
            "3.4",
            "C0 E0 80 F0 80 80 F8 80 80 80 FC 80 80 80 80 DF EF BF F7 BF BF FB BF BF BF FD BF BF BF BF",
            fffd(1 + 2 + 3 + 4 + 5 + 1 + 1 + 3 + 4 + 5),
            0,
        )

        // 3.5 impossible bytes
        row("3.5.1", "FE", fffd(1), 0)
        row("3.5.2", "FF", fffd(1), 0)
        row("3.5.3", "FE FE FF FF", fffd(4), 0)

        // 4 overlong forms: every byte is its own replacement (C0 and C1 are never valid; E0 wants A0.., F0 wants 90..)
        row("4.1.1", "C0 AF", fffd(2), 0)
        row("4.1.2", "E0 80 AF", fffd(3), 0)
        row("4.1.3", "F0 80 80 AF", fffd(4), 0)
        row("4.1.4", "F8 80 80 80 AF", fffd(5), 0)
        row("4.1.5", "FC 80 80 80 80 AF", fffd(6), 0)
        row("4.2.1", "C1 BF", fffd(2), 0)
        row("4.2.2", "E0 9F BF", fffd(3), 0)
        row("4.2.3", "F0 8F BF BF", fffd(4), 0)
        row("4.2.4", "F8 87 BF BF BF", fffd(5), 0)
        row("4.2.5", "FC 83 BF BF BF BF", fffd(6), 0)
        row("4.3.1", "C0 80", fffd(2), 0)
        row("4.3.2", "E0 80 80", fffd(3), 0)
        row("4.3.3", "F0 80 80 80", fffd(4), 0)
        row("4.3.4", "F8 80 80 80 80", fffd(5), 0)
        row("4.3.5", "FC 80 80 80 80 80", fffd(6), 0)

        // 5.1 / 5.2 surrogates encoded in UTF-8 (CESU-style): ED caps its first continuation at 9F, so each of the
        // three bytes is replaced on its own.
        row("5.1.1", "ED A0 80", fffd(3), 0)
        row("5.1.2", "ED AD BF", fffd(3), 0)
        row("5.1.3", "ED AE 80", fffd(3), 0)
        row("5.1.4", "ED AF BF", fffd(3), 0)
        row("5.1.5", "ED B0 80", fffd(3), 0)
        row("5.1.6", "ED BE 80", fffd(3), 0)
        row("5.1.7", "ED BF BF", fffd(3), 0)
        val highs = listOf("ED A0 80", "ED AD BF", "ED AE 80", "ED AF BF")
        val lows = listOf("ED B0 80", "ED BF BF")
        var n = 1
        for (h in highs) for (l in lows) row("5.2.${n++}", "$h $l", fffd(6), 0)

        // 5.3 noncharacters are well-formed UTF-8 and must decode as themselves
        row("5.3.1", "EF BF BE", "\uFFFE", -1)
        row("5.3.2", "EF BF BF", "\uFFFF", -1)
        val fdd = (0xFDD0..0xFDEF)
        row(
            "5.3.3",
            fdd.joinToString(
                " ",
            ) { cp -> "EF " + (0x80 or ((cp shr 6) and 0x3F)).toString(16) + " " + (0x80 or (cp and 0x3F)).toString(16) },
            fdd.joinToString("") { it.toChar().toString() },
            -1,
        )
        val plane = (1..10)
        val planeHex =
            plane.joinToString(" ") { p ->
                listOf(0xFFFE, 0xFFFF).joinToString(" ") { low -> fourByte((p shl 16) or low) }
            }
        row("5.3.4", planeHex, plane.joinToString("") { p -> codePoint((p shl 16) or 0xFFFE) + codePoint((p shl 16) or 0xFFFF) }, -1)
        return t
    }

    private fun fourByte(cp: Int): String =
        listOf(0xF0 or (cp shr 18), 0x80 or ((cp shr 12) and 0x3F), 0x80 or ((cp shr 6) and 0x3F), 0x80 or (cp and 0x3F))
            .joinToString(" ") { it.toString(16).uppercase() }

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
        table
        for (c in cases) {
            val o = Utf8Oracle.decode(c.bytes)
            assertEquals(c.expected, o.text, "oracle vs pinned, Kuhn ${c.clause}")
            assertEquals(c.malformedAt, o.firstMalformed, "oracle offset vs pinned, Kuhn ${c.clause}")
        }
        assertContentEquals(hexBytes("41 42"), byteArrayOf(0x41, 0x42))
    }
}
