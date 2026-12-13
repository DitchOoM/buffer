package com.ditchoom.buffer.conformance

import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The UTF-8 decode vectors of the WHATWG Encoding tests in web-platform-tests (`encoding/textdecoder-fatal.any.js`,
 * `encoding/textdecoder-byte-order-marks.any.js`, `encoding/textdecoder-ignorebom.any.js`), pinned as hex rows. The
 * test files are (c) web-platform-tests contributors, 3-Clause BSD licence
 * (https://github.com/web-platform-tests/wpt/blob/master/LICENSE.md). The vectors are data (byte lists and names);
 * they are reproduced here under that licence, with the licence notice kept in this header. The harness around them is
 * not WPT's: a TextDecoder with `fatal: true` is [Utf8.Strict] here, one with `fatal: false` is [Utf8.Lenient].
 */
class Utf8WptTable {
    private val fatal =
        listOf(
            "invalid code" to "FF",
            "ends early" to "C0",
            "ends early 2" to "E0",
            "invalid trail" to "C0 00",
            "invalid trail 2" to "C0 C0",
            "invalid trail 3" to "E0 00",
            "invalid trail 4" to "E0 C0",
            "invalid trail 5" to "E0 80 00",
            "invalid trail 6" to "E0 80 C0",
            "> 0x10FFFF" to "FC 80 80 80 80 80",
            "obsolete lead byte" to "FE 80 80 80 80 80",
            "overlong U+0000 - 2 bytes" to "C0 80",
            "overlong U+0000 - 3 bytes" to "E0 80 80",
            "overlong U+0000 - 4 bytes" to "F0 80 80 80",
            "overlong U+0000 - 5 bytes" to "F8 80 80 80 80",
            "overlong U+0000 - 6 bytes" to "FC 80 80 80 80 80",
            "overlong U+007F - 2 bytes" to "C1 BF",
            "overlong U+007F - 3 bytes" to "E0 81 BF",
            "overlong U+007F - 4 bytes" to "F0 80 81 BF",
            "overlong U+007F - 5 bytes" to "F8 80 80 81 BF",
            "overlong U+007F - 6 bytes" to "FC 80 80 80 81 BF",
            "overlong U+07FF - 3 bytes" to "E0 9F BF",
            "overlong U+07FF - 4 bytes" to "F0 80 9F BF",
            "overlong U+07FF - 5 bytes" to "F8 80 80 9F BF",
            "overlong U+07FF - 6 bytes" to "FC 80 80 80 9F BF",
            "overlong U+FFFF - 4 bytes" to "F0 8F BF BF",
            "overlong U+FFFF - 5 bytes" to "F8 80 8F BF BF",
            "overlong U+FFFF - 6 bytes" to "FC 80 80 8F BF BF",
            "overlong U+10FFFF - 5 bytes" to "F8 84 8F BF BF",
            "overlong U+10FFFF - 6 bytes" to "FC 80 84 8F BF BF",
            "lead surrogate" to "ED A0 80",
            "trail surrogate" to "ED B0 80",
            "surrogate pair" to "ED A0 80 ED B0 80",
        )

    private val ledger =
        linkedMapOf<String, String>().apply {
            for ((name, _) in fatal) put("fatal:$name", "textdecoder-fatal.any.js: $name")
            put("fatal-recovers", "textdecoder-fatal.any.js: an error with fatal does not prevent future decodes")
            put("bom-stripped", "textdecoder-byte-order-marks.any.js: a leading UTF-8 BOM is dropped")
            put("ignorebom", "textdecoder-ignorebom.any.js: ignoreBOM keeps the BOM")
            put("labels", "textdecoder-labels.any.js: encoding label lookup")
            put("streaming-api", "textdecoder-streaming.any.js: the decode({stream}) call shape")
            put("legacy", "legacy single-byte and multi-byte encodings")
        }
    private val table = ConformanceTable("utf8-wpt", "web-platform-tests encoding/ (UTF-8 decode)", ledger)

    init {
        for ((name, hex) in fatal) {
            val bytes = hexBytes(hex)
            val o = Utf8Oracle.decode(bytes)
            table.row("wpt-fatal-$name", "fatal:$name", "fatal decode of $hex is an error; non-fatal substitutes", {
                // the WPT vectors are all ill-formed from byte 0 or after a valid prefix; the offset is the oracle's
                checkDecodeEverywhere(bytes, o.text, o.firstMalformed)
                checkStreamingEverySplit(bytes, o.text, o.firstMalformed)
                forEachReadBuffer(bytes) { label, b ->
                    assertFailsWith<MalformedTextException.IllFormedBytes>(
                        "fatal must throw [$label]",
                    ) { b.readText(bytes.size, Utf8.Strict) }
                }
            })
        }
        table
            .row("wpt-fatal-recovers", "fatal-recovers", "a rejected read leaves the buffer reusable: the next read succeeds", {
                val whole = hexBytes("E2 99 A5")
                val b = readBufferOf(whole)
                assertEquals("\u2665", b.readText(3, Utf8.Strict))
                b.position(0)
                assertFailsWith<MalformedTextException.IllFormedBytes> { b.readText(2, Utf8.Strict) }
                assertEquals(0, b.position())
                assertEquals("\u2665", b.readText(3, Utf8.Strict))
            })
        table.gap(
            "bom-stripped",
            "TextDecoder drops a leading EF BB BF; this library decodes bytes to text without BOM interpretation (RFC 3629 s6 allows either), pinned by the utf8-spec bom rows",
        )
        table.gap("ignorebom", "no BOM stripping exists, so there is no ignoreBOM switch to test")
        table.gap("labels", "the library has an enum of charsets, not WHATWG encoding labels")
        table.gap(
            "streaming-api",
            "decode({stream}) is the TextDecoder call shape; the streaming behaviour itself is every-split rows in utf8-spec",
        )
        table.gap("legacy", "WHATWG legacy encodings (Shift_JIS, GBK, windows-125x...) are not charsets this library offers")
    }

    @Test
    fun ledgerIsComplete() {
        table.verifyLedger()
    }

    @Test
    fun everyRowHolds() {
        table.runAll()
    }
}
