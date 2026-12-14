package com.ditchoom.buffer.text.conformance

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.StreamingStringDecoder
import com.ditchoom.buffer.StreamingStringDecoderConfig
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.text.readString
import com.ditchoom.buffer.text.writeString
import com.ditchoom.buffer.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * The non-UTF-8 charsets `readString` / `writeString` / `StreamingStringDecoder` offer: ISO-8859-1, US-ASCII, and
 * UTF-16 BE / LE / BOM-detecting (RFC 2781), with the UTF-16 surrogate cases of the WHATWG tests
 * (web-platform-tests `encoding/textdecoder-utf16-surrogates.any.js`, (c) web-platform-tests contributors, 3-Clause
 * BSD licence, https://github.com/web-platform-tests/wpt/blob/master/LICENSE.md; the vectors are reproduced as data).
 *
 * The contract split matches the one `StringCharsetParityTest` already holds: UTF-8, UTF-16 BE/LE, ISO-8859-1 and
 * US-ASCII must work on every platform; UTF-16 with a BOM and UTF-32 may be absent (`UnsupportedOperationException`),
 * and an absent charset is counted as skipped, not passed. `readString` over bytes that are ill-formed for the charset
 * is platform-defined (the JVM raises, the others substitute), so such rows accept a raise or the exact substitution;
 * `StreamingStringDecoder` in REPLACE mode is exact everywhere.
 */
class CharsetTable {
    /** Decode offered on every platform. */
    private val required = setOf(Charset.UTF8, Charset.UTF16BigEndian, Charset.UTF16LittleEndian, Charset.ASCII, Charset.ISOLatin1)

    /** Encode offered on every platform: the JS and WasmJs backends encode UTF-8 only (see StringCharsetParityTest). */
    private val requiredWrite = setOf(Charset.UTF8)

    private val ledger =
        linkedMapOf(
            "latin1-all-bytes" to "ISO-8859-1: bytes 0x00..0xFF are U+0000..U+00FF, decode and encode",
            "latin1-unmappable" to "ISO-8859-1: a char above U+00FF cannot be encoded (raise, or '?'), never truncated",
            "ascii-all-bytes" to "US-ASCII: bytes 0x00..0x7F are themselves",
            "ascii-high-bytes" to "US-ASCII: a byte above 0x7F is ill-formed (raise, or U+FFFD), never a Latin-1 or windows-1252 char",
            "ascii-unmappable" to "US-ASCII: a char above U+007F cannot be encoded (raise, or '?')",
            "rfc2781-2.1-encode" to "RFC 2781 s2.1: BMP chars as one big/little-endian 16-bit unit, others as a surrogate pair",
            "rfc2781-2.2-decode" to "RFC 2781 s2.2: decode of units and surrogate pairs, both byte orders",
            "rfc2781-4.3-bom" to "RFC 2781 s4.3: FE FF big-endian, FF FE little-endian, none is big-endian; BE/LE variants keep U+FEFF",
            "rfc2781-3.3-write-bom" to "RFC 2781 s3.3: UTF-16 writes either a BOM then big-endian, or big-endian alone; it reads back",
            "wpt-utf16-surrogates" to "WPT utf16-surrogates: a lone or swapped surrogate decodes to U+FFFD",
            "truncated-unit" to "an odd trailing byte is one ill-formed unit (U+FFFD in REPLACE mode)",
            "roundtrip-text" to "write then read is the identity for text every charset can represent",
            "streaming-split" to "StreamingStringDecoder at every split, including inside a code unit and inside a surrogate pair",
            "streaming-ill-formed" to "StreamingStringDecoder REPLACE of the ill-formed vectors, at every split",
            "utf32" to "UTF-32 BE/LE/BOM: offered on the JVM only; elsewhere an explicit UnsupportedOperationException",
        )
    private val table = ConformanceTable("charsets", "RFC 2781; ISO 8859-1; RFC 20 (ASCII); WPT encoding/", ledger)
    private val skipped = mutableListOf<String>()

    private val factories = listOf("default" to BufferFactory.Default, "managed" to BufferFactory.managed())

    /** Writes [text] under [charset]; null when the platform does not offer it. Fails for a required charset. */
    private fun write(
        text: String,
        charset: Charset,
        factory: BufferFactory,
    ): ByteArray? {
        val b = factory.allocate(((charset.maxBytesPerChar * text.length).toInt() + 8).bytes)
        try {
            b.writeString(text, charset)
        } catch (e: UnsupportedOperationException) {
            if (charset in requiredWrite) fail("$charset must be encodable on every platform: $e")
            skipped += "write $charset"
            return null
        }
        val n = b.position()
        b.resetForRead()
        return b.readByteArray(n)
    }

    private fun read(
        bytes: ByteArray,
        charset: Charset,
        factory: BufferFactory,
    ): String? {
        val b = factory.allocate((bytes.size + 1).bytes)
        b.writeBytes(bytes)
        b.resetForRead()
        return try {
            b.readString(bytes.size, charset)
        } catch (e: UnsupportedOperationException) {
            if (charset in required) fail("$charset must be offered on every platform: $e")
            skipped += "read $charset"
            null
        }
    }

    /** readString over [bytes] ill-formed for the charset: a raise, or exactly [lenient]. */
    private fun readIllFormed(
        bytes: ByteArray,
        charset: Charset,
        lenient: String,
        label: String,
    ) {
        for ((fname, factory) in factories) {
            val b = factory.allocate((bytes.size + 1).bytes)
            b.writeBytes(bytes)
            b.resetForRead()
            val got =
                try {
                    b.readString(bytes.size, charset)
                } catch (e: UnsupportedOperationException) {
                    if (charset in required) fail("$charset must be offered everywhere: $e")
                    return
                } catch (e: Throwable) {
                    continue // the platform reports ill-formed bytes
                }
            assertEquals(lenient, got, "$label readString($charset) [$fname]")
        }
    }

    private fun unitsBE(vararg units: Int): ByteArray {
        val out = ByteArray(units.size * 2)
        for ((i, u) in units.withIndex()) {
            out[2 * i] = (u shr 8).toByte()
            out[2 * i + 1] = u.toByte()
        }
        return out
    }

    private fun swap(b: ByteArray): ByteArray = ByteArray(b.size) { b[it xor 1] }

    /** UTF-16 oracle: unit by unit, a lone surrogate or a trailing odd byte is one U+FFFD. */
    private fun utf16Oracle(
        bytes: ByteArray,
        bigEndian: Boolean,
    ): String {
        val sb = StringBuilder()
        val units = bytes.size / 2
        var i = 0

        fun unit(k: Int): Int {
            val a = bytes[2 * k].toInt() and 0xFF
            val b = bytes[2 * k + 1].toInt() and 0xFF
            return if (bigEndian) (a shl 8) or b else (b shl 8) or a
        }
        while (i < units) {
            val u = unit(i)
            when {
                u in 0xD800..0xDBFF && i + 1 < units && unit(i + 1) in 0xDC00..0xDFFF -> {
                    sb.append(u.toChar()).append(unit(i + 1).toChar())
                    i += 2
                }
                u in 0xD800..0xDFFF -> {
                    sb.append('\uFFFD')
                    i++
                }
                else -> {
                    sb.append(u.toChar())
                    i++
                }
            }
        }
        if (bytes.size % 2 == 1) sb.append('\uFFFD')
        return sb.toString()
    }

    private fun streamAll(
        bytes: ByteArray,
        charset: Charset,
        cuts: IntArray,
    ): String? {
        val decoder =
            try {
                StreamingStringDecoder(
                    StreamingStringDecoderConfig(
                        charset = charset,
                        onMalformedInput = com.ditchoom.buffer.DecoderErrorAction.REPLACE,
                        onUnmappableCharacter = com.ditchoom.buffer.DecoderErrorAction.REPLACE,
                    ),
                )
            } catch (e: UnsupportedOperationException) {
                // Apple's streaming decoder offers UTF-8 only; every other charset is an explicit refusal there
                if (charset == Charset.UTF8) fail("UTF-8 streaming must be offered everywhere: $e")
                skipped += "stream $charset"
                return null
            }
        val out = StringBuilder()
        try {
            for (i in 1 until cuts.size) decoder.decode(readBufferOf(bytes.copyOfRange(cuts[i - 1], cuts[i])), out)
            decoder.finish(out)
        } finally {
            decoder.close()
        }
        return out.toString()
    }

    private fun streamEverySplit(
        bytes: ByteArray,
        charset: Charset,
        expected: String,
    ) {
        val n = bytes.size
        for (k in 0..n) {
            val got = streamAll(bytes, charset, intArrayOf(0, k, n)) ?: return
            assertEquals(expected, got, "streaming $charset split at $k of $n")
        }
        streamAll(bytes, charset, IntArray(n + 1) { it })?.let { assertEquals(expected, it, "streaming $charset byte by byte") }
    }

    private fun row(
        clause: String,
        id: String,
        summary: String,
        check: () -> Unit,
    ) = table.row(id, clause, summary, check)

    init {
        row("latin1-all-bytes", "latin1-decode-all-256", "every byte value decodes to the code point of the same number") {
            val all = ByteArray(256) { it.toByte() }
            val want = CharArray(256) { it.toChar() }.concatToString()
            for ((n, f) in factories) assertEquals(want, read(all, Charset.ISOLatin1, f), "readString [$n]")
            streamAll(all, Charset.ISOLatin1, intArrayOf(0, 100, 256))?.let { assertEquals(want, it, "streaming") }
            streamEverySplit(all.copyOfRange(120, 140), Charset.ISOLatin1, want.substring(120, 140))
        }
        row("latin1-all-bytes", "latin1-encode-all-256", "every char U+0000..U+00FF encodes to the byte of the same number") {
            val text = CharArray(256) { it.toChar() }.concatToString()
            for ((n, f) in factories) {
                val got = write(text, Charset.ISOLatin1, f) ?: return@row
                assertContentEquals(ByteArray(256) { it.toByte() }, got, "writeString [$n]")
            }
        }
        row(
            "latin1-unmappable",
            "latin1-encode-above-ff",
            "U+0100, U+20AC, U+FFFD and a supplementary char are not truncated to a low byte",
        ) {
            for (text in listOf("\u0100", "\u20AC", "\uFFFD", codePoint(0x1F600), "A\u0141B")) {
                for ((n, f) in factories) {
                    val bytes =
                        try {
                            write(text, Charset.ISOLatin1, f)
                        } catch (e: Throwable) {
                            continue // raising is allowed
                        } ?: continue
                    // the substitution must be '?' per char/code point, never a truncated byte
                    val s = bytes.map { it.toInt() and 0xFF }
                    for (b in s) {
                        if (b != 0x3F &&
                            b != 'A'.code &&
                            b != 'B'.code
                        ) {
                            fail("Latin-1 encode of ${text.map { it.code.toString(16) }} produced byte 0x${b.toString(16)} [$n]")
                        }
                    }
                }
            }
        }
        row("ascii-all-bytes", "ascii-roundtrip-0-7f", "bytes 0x00..0x7F decode to themselves and encode back") {
            val all = ByteArray(128) { it.toByte() }
            val want = CharArray(128) { it.toChar() }.concatToString()
            for ((n, f) in factories) {
                assertEquals(want, read(all, Charset.ASCII, f), "decode [$n]")
                assertContentEquals(all, write(want, Charset.ASCII, f) ?: continue, "encode [$n]")
            }
            streamAll(all, Charset.ASCII, intArrayOf(0, 50, 128))?.let { assertEquals(want, it) }
        }
        row(
            "ascii-high-bytes",
            "ascii-decode-80-ff",
            "every byte 0x80..0xFF is ill-formed ASCII: never a Latin-1 or windows-1252 character",
        ) {
            for (b in 0x80..0xFF) {
                val bytes = byteArrayOf('A'.code.toByte(), b.toByte(), 'Z'.code.toByte())
                readIllFormed(bytes, Charset.ASCII, "A\uFFFDZ", "byte 0x${b.toString(16)}")
                streamAll(
                    bytes,
                    Charset.ASCII,
                    intArrayOf(0, 3),
                )?.let { assertEquals("A\uFFFDZ", it, "streaming REPLACE of byte 0x${b.toString(16)}") }
                streamAll(bytes, Charset.ASCII, intArrayOf(0, 1, 3))?.let {
                    assertEquals("A\uFFFDZ", it, "streaming REPLACE split of byte 0x${b.toString(16)}")
                }
            }
        }
        row("ascii-unmappable", "ascii-encode-above-7f", "chars above U+007F are rejected or '?', never truncated") {
            for (text in listOf("\u0080", "\u00E9", "\u20AC", "\u0141", codePoint(0x1F600))) {
                for ((n, f) in factories) {
                    val bytes =
                        try {
                            write(text, Charset.ASCII, f)
                        } catch (e: Throwable) {
                            continue
                        } ?: continue
                    for (b in bytes) {
                        if ((b.toInt() and 0xFF) !=
                            0x3F
                        ) {
                            fail(
                                "ASCII encode of ${text.map {
                                    it.code.toString(
                                        16,
                                    )
                                }} produced byte 0x${(b.toInt() and 0xFF).toString(16)} [$n]",
                            )
                        }
                    }
                }
            }
        }

        val sample = "A\u00E9\u20AC\uFFFF\uD7FF\uE000"
        val pair = codePoint(0x10000) + codePoint(0x10FFFF) + codePoint(0x1F600)
        for ((name, cs, be) in listOf(Triple("be", Charset.UTF16BigEndian, true), Triple("le", Charset.UTF16LittleEndian, false))) {
            row(
                "rfc2781-2.1-encode",
                "utf16$name-encode-units",
                "BMP chars, the edges around the surrogate gap, and supplementary pairs encode to their units",
            ) {
                val units = intArrayOf(0x41, 0xE9, 0x20AC, 0xFFFF, 0xD7FF, 0xE000, 0xD800, 0xDC00, 0xDBFF, 0xDFFF, 0xD83D, 0xDE00)
                val want = unitsBE(*units).let { if (be) it else swap(it) }
                for ((n, f) in factories) assertContentEquals(want, write(sample + pair, cs, f) ?: continue, "[$n]")
            }
            row("rfc2781-2.2-decode", "utf16$name-decode-units", "units and pairs decode") {
                val bytes = unitsBE(0x41, 0xE9, 0x20AC, 0xD800, 0xDC00, 0xDBFF, 0xDFFF).let { if (be) it else swap(it) }
                for ((n, f) in factories) {
                    assertEquals(
                        "A\u00E9\u20AC" + codePoint(0x10000) + codePoint(0x10FFFF),
                        read(bytes, cs, f),
                        "[$n]",
                    )
                }
            }
            row("roundtrip-text", "utf16$name-roundtrip", "text with every width round trips") {
                for ((n, f) in factories) {
                    val bytes = write(sample + pair, cs, f) ?: continue
                    assertEquals(sample + pair, read(bytes, cs, f), "[$n]")
                }
            }
            row(
                "wpt-utf16-surrogates",
                "utf16$name-wpt-surrogates",
                "lone lead, lone trail, unmatched lead/trail with a following unit, swapped pair",
            ) {
                val cases =
                    listOf(
                        unitsBE(0xD800) to "\uFFFD",
                        unitsBE(0xDC00) to "\uFFFD",
                        unitsBE(0xD800, 0x0000) to "\uFFFD\u0000",
                        unitsBE(0xDC00, 0x0000) to "\uFFFD\u0000",
                        unitsBE(0xDC00, 0xD800) to "\uFFFD\uFFFD",
                        unitsBE(0xD800, 0xD800, 0xDC00) to "\uFFFD" + codePoint(0x10000),
                        unitsBE(0x41, 0xDBFF, 0x42) to "A\uFFFDB",
                    )
                for ((bytesBE, want) in cases) {
                    val bytes = if (be) bytesBE else swap(bytesBE)
                    assertEquals(want, utf16Oracle(bytes, be), "oracle self-check")
                    readIllFormed(bytes, cs, want, "wpt")
                    streamEverySplit(bytes, cs, want)
                }
            }
            row("truncated-unit", "utf16$name-odd-byte", "a trailing odd byte is one ill-formed unit") {
                val whole = unitsBE(0x41, 0x20AC).let { if (be) it else swap(it) }
                for (cut in listOf(1, 3)) {
                    val bytes = whole.copyOf(cut)
                    assertEquals(utf16Oracle(bytes, be), utf16Oracle(bytes, be))
                    readIllFormed(bytes, cs, utf16Oracle(bytes, be), "odd")
                    streamEverySplit(bytes, cs, utf16Oracle(bytes, be))
                }
            }
            row(
                "streaming-split",
                "utf16$name-streaming-every-split",
                "text of every width at every split of every byte, inside units and pairs",
            ) {
                // the bytes are built by hand, so a platform that cannot encode this charset is still held to its decode
                val units = intArrayOf(0x41, 0xE9, 0x20AC, 0xFFFF, 0xD7FF, 0xE000, 0xD800, 0xDC00, 0xDBFF, 0xDFFF, 0xD83D, 0xDE00)
                val bytes = unitsBE(*units).let { if (be) it else swap(it) }
                streamEverySplit(bytes, cs, sample + pair)
            }
        }
        row(
            "rfc2781-4.3-bom",
            "utf16-bom-detect",
            "FE FF is big-endian, FF FE is little-endian, no BOM is big-endian; the BOM is not text",
        ) {
            val be = hexBytes("FE FF 00 41 20 AC")
            val le = hexBytes("FF FE 41 00 AC 20")
            val none = hexBytes("00 41 20 AC")
            for ((n, f) in factories) {
                read(be, Charset.UTF16, f)?.let { assertEquals("A\u20AC", it, "BE BOM [$n]") }
                read(le, Charset.UTF16, f)?.let { assertEquals("A\u20AC", it, "LE BOM [$n]") }
                read(none, Charset.UTF16, f)?.let { assertEquals("A\u20AC", it, "no BOM [$n]") }
            }
            streamAll(be, Charset.UTF16, intArrayOf(0, 3, 6))?.let { assertEquals("A\u20AC", it, "streaming BE BOM split in the unit") }
            streamAll(le, Charset.UTF16, intArrayOf(0, 1, 6))?.let { assertEquals("A\u20AC", it, "streaming LE BOM split after 1 byte") }
        }
        row("rfc2781-4.3-bom", "utf16-be-le-keep-feff", "UTF-16BE/LE do not interpret a BOM: U+FEFF is text") {
            for ((n, f) in factories) {
                assertEquals("\uFEFFA", read(hexBytes("FE FF 00 41"), Charset.UTF16BigEndian, f), "BE [$n]")
                assertEquals("\uFEFFA", read(hexBytes("FF FE 41 00"), Charset.UTF16LittleEndian, f), "LE [$n]")
            }
        }
        row(
            "rfc2781-3.3-write-bom",
            "utf16-write-reads-back",
            "writeString(UTF16) is a BOM-led stream in either byte order, or big-endian without a BOM, and reads back",
        ) {
            for ((n, f) in factories) {
                val bytes = write(sample + pair, Charset.UTF16, f) ?: return@row
                // RFC 2781 s3.3: a BOM says the byte order, so FE FF + big-endian and FF FE + little-endian are both right
                val units = unitsBE(0x41, 0xE9, 0x20AC, 0xFFFF, 0xD7FF, 0xE000, 0xD800, 0xDC00, 0xDBFF, 0xDFFF, 0xD83D, 0xDE00)
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                val body =
                    when {
                        b0 == 0xFE && b1 == 0xFF -> bytes.copyOfRange(2, bytes.size)
                        b0 == 0xFF && b1 == 0xFE -> swap(bytes.copyOfRange(2, bytes.size))
                        else -> bytes
                    }
                assertContentEquals(units, body, "units in the order the BOM names [$n]")
                assertEquals(sample + pair, read(bytes, Charset.UTF16, f), "reads back [$n]")
            }
        }
        row("roundtrip-text", "latin1-ascii-roundtrip", "Latin-1 text and ASCII text round trip") {
            for ((n, f) in factories) {
                write(
                    "caf\u00E9 \u00FF",
                    Charset.ISOLatin1,
                    f,
                )?.let { assertEquals("caf\u00E9 \u00FF", read(it, Charset.ISOLatin1, f), "latin1 [$n]") }
                write("plain ascii ~", Charset.ASCII, f)?.let { assertEquals("plain ascii ~", read(it, Charset.ASCII, f), "ascii [$n]") }
            }
        }
        row(
            "utf32",
            "utf32-offered-or-explicitly-unsupported",
            "UTF-32 either round trips or says UnsupportedOperationException; never garbage",
        ) {
            for (cs in listOf(Charset.UTF32, Charset.UTF32BigEndian, Charset.UTF32LittleEndian)) {
                for ((n, f) in factories) {
                    val bytes = write("A\u20AC" + codePoint(0x1F600), cs, f) ?: continue
                    val back = read(bytes, cs, f) ?: continue
                    assertEquals("A\u20AC" + codePoint(0x1F600), back, "$cs [$n]")
                }
            }
        }
        row(
            "streaming-ill-formed",
            "utf16-streaming-lone-surrogates-every-split",
            "lone and swapped surrogates in both byte orders, REPLACE at every split",
        ) {
            for (be in listOf(true, false)) {
                val cs = if (be) Charset.UTF16BigEndian else Charset.UTF16LittleEndian
                val mixed = unitsBE(0x41, 0xDC00, 0xD800, 0x42, 0xD83D, 0xDE00, 0xDBFF).let { if (be) it else swap(it) }
                streamEverySplit(mixed, cs, utf16Oracle(mixed, be))
            }
        }
        table.gap(
            "utf32",
            "UTF-32 decode/encode edge cases (code points above U+10FFFF, surrogate scalars, BOM) are JVM-only behaviour of the JDK codec; nothing is offered elsewhere to hold a shared table to",
        )
    }

    @Test
    fun ledgerIsComplete() {
        table.verifyLedger()
    }

    @Test
    fun everyRowHolds() {
        table.runAll()
        println("conformance[charsets] skipped (charset not offered on this platform): ${skipped.distinct().sorted()}")
    }
}
