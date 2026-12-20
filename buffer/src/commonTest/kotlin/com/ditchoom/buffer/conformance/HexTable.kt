package com.ditchoom.buffer.conformance

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.decodeHexInto
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.encodeHexInto
import com.ditchoom.buffer.fromHexString
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readBytes
import com.ditchoom.buffer.toHexString
import com.ditchoom.buffer.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * RFC 4648 section 8 (Base 16), with the section 10 vectors, against `encodeHexInto`, `decodeHexInto`, `toHexString`
 * and `BufferFactory.fromHexString`. Decode is case-insensitive (s8: "the standard case-insensitive hex encoding");
 * the encoder defaults to lower case and has an upper-case switch. RFC 4648 s3.3 requires everything outside
 * `0-9A-Fa-f` to be rejected, and an odd count cannot be a whole number of bytes.
 */
class HexTable {
    private val ledger =
        linkedMapOf(
            "s8-alphabet" to "RFC 4648 s8: the alphabet 0-9, A-F (and a-f), each of the 256 byte values encodes to its two digits",
            "s10-vectors" to "RFC 4648 s10: BASE16(\"\") .. BASE16(\"foobar\")",
            "s8-case" to "RFC 4648 s8: decode is case-insensitive; encode honours the upper-case switch and defaults to lower case",
            "s3.3-odd-length" to "an odd number of digits is not a whole number of bytes and is rejected",
            "s3.3-invalid-chars" to "RFC 4648 s3.3: every byte (and every UTF-16 char) outside the alphabet is rejected in either nibble",
            "s3.3-prefix-whitespace" to "'0x' prefixes, whitespace, signs and separators are not part of base16 and are rejected",
            "round-trip" to "every byte value, and lengths 0..40, round trip through every buffer kind pair and through the String forms",
            "position" to
                "relative forms advance the source and the destination by exactly the bytes consumed and produced; toHexString does not consume",
            "split" to "an encoding cut at every even offset decodes piecewise to the whole, as windows and as slices",
            "streaming-state" to "a cut that falls between the two digits of one byte",
        )
    private val table = ConformanceTable("hex", "RFC 4648 section 8, 10", ledger)

    private val factories =
        listOf(
            "default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun ascii(text: String): ByteArray = ByteArray(text.length) { text[it].code.toByte() }

    private fun refHex(
        data: ByteArray,
        upper: Boolean,
    ): String {
        val digits = if (upper) "0123456789ABCDEF" else "0123456789abcdef"
        val sb = StringBuilder()
        for (b in data) {
            val v = b.toInt() and 0xFF
            sb.append(digits[v shr 4]).append(digits[v and 15])
        }
        return sb.toString()
    }

    private fun encode(
        data: ByteArray,
        upper: Boolean,
        sf: BufferFactory,
        df: BufferFactory,
    ): String {
        val src = sf.allocate((data.size + 1).bytes)
        src.writeBytes(data)
        src.resetForRead()
        val dst = df.allocate((data.size * 2 + 1).bytes)
        src.encodeHexInto(dst, upper)
        assertEquals(data.size * 2, dst.position())
        assertEquals(data.size, src.position())
        dst.resetForRead()
        val out = dst.readByteArray(data.size * 2)
        return CharArray(out.size) { (out[it].toInt() and 0xFF).toChar() }.concatToString()
    }

    private fun decode(
        text: ByteArray,
        sf: BufferFactory,
        df: BufferFactory,
    ): ByteArray? {
        val src = sf.allocate((text.size + 1).bytes)
        src.writeBytes(text)
        src.resetForRead()
        val dst = df.allocate((text.size / 2 + 1).bytes)
        try {
            src.decodeHexInto(dst)
        } catch (
            @Suppress("SwallowedException") e: IllegalArgumentException,
        ) {
            return null
        }
        assertEquals(text.size, src.position())
        val n = dst.position()
        dst.resetForRead()
        return dst.readByteArray(n)
    }

    private inline fun everyKind(block: (String, BufferFactory, BufferFactory) -> Unit) {
        for ((sn, sf) in factories) for ((dn, df) in factories) block("$sn->$dn", sf, df)
    }

    private fun rejects(
        text: ByteArray,
        why: String,
    ) {
        everyKind { label, sf, df ->
            val got = decode(text, sf, df)
            if (got !=
                null
            ) {
                fail(
                    "accepted ${text.map {
                        (it.toInt() and 0xFF).toString(
                            16,
                        )
                    }} ($why) [$label], decoded to ${got.map { (it.toInt() and 0xFF).toString(16) }}",
                )
            }
        }
    }

    private fun stringFormRejects(
        text: String,
        why: String,
    ) {
        val got =
            try {
                BufferFactory.Default.fromHexString(text)
            } catch (
                @Suppress("SwallowedException") e: IllegalArgumentException,
            ) {
                return
            }
        fail("fromHexString accepted \"${text.map { it.code.toString(16) }}\" ($why), decoded to ${got.remaining()} bytes")
    }

    private fun row(
        clause: String,
        id: String,
        summary: String,
        check: () -> Unit,
    ) = table.row(id, clause, summary, check)

    init {
        val vectors =
            listOf(
                "" to "",
                "f" to "66",
                "fo" to "666F",
                "foo" to "666F6F",
                "foob" to "666F6F62",
                "fooba" to "666F6F6261",
                "foobar" to "666F6F626172",
            )
        for ((plain, hex) in vectors) {
            row("s10-vectors", "s10-\"$plain\"", "BASE16(\"$plain\") = \"$hex\"") {
                val data = ascii(plain)
                everyKind { label, sf, df ->
                    assertEquals(hex, encode(data, true, sf, df), "upper [$label]")
                    assertEquals(hex.lowercase(), encode(data, false, sf, df), "lower [$label]")
                    assertContentEquals(data, decode(ascii(hex), sf, df), "decode upper [$label]")
                    assertContentEquals(data, decode(ascii(hex.lowercase()), sf, df), "decode lower [$label]")
                }
                assertContentEquals(data, BufferFactory.Default.fromHexString(hex).let { it.readByteArray(it.remaining()) })
                val b = BufferFactory.Default.allocate((data.size + 1).bytes)
                b.writeBytes(data)
                b.resetForRead()
                assertEquals(hex.lowercase(), b.toHexString())
                assertEquals(hex, b.toHexString(upperCase = true))
            }
        }
        row("s8-alphabet", "alphabet-every-byte", "each of the 256 byte values encodes to its two digits and decodes back, in both cases") {
            for (v in 0..255) {
                val data = byteArrayOf(v.toByte())
                assertEquals(refHex(data, false), encode(data, false, BufferFactory.Default, BufferFactory.Default), "lower $v")
                assertEquals(refHex(data, true), encode(data, true, BufferFactory.managed(), BufferFactory.Default), "upper $v")
                assertContentEquals(
                    data,
                    decode(ascii(refHex(data, false)), BufferFactory.Default, BufferFactory.managed()),
                    "decode lower $v",
                )
                assertContentEquals(
                    data,
                    decode(ascii(refHex(data, true)), BufferFactory.managed(), BufferFactory.Default),
                    "decode upper $v",
                )
            }
        }
        row("s8-case", "case-mixed", "mixed-case input decodes, digit by digit") {
            val data = hexBytes("AB CD EF 01 23 45 67 89")
            for (text in listOf("abCDeF0123456789", "ABcdEF0123456789", "aBcDeF0123456789", "AbCdEf0123456789")) {
                everyKind { label, sf, df -> assertContentEquals(data, decode(ascii(text), sf, df), "$text [$label]") }
            }
        }
        row("s8-case", "case-default-is-lower", "the encoder's default is lower case, the switch gives upper case") {
            val data = hexBytes("AB CD EF 0A")
            assertEquals("abcdef0a", encode(data, false, BufferFactory.Default, BufferFactory.Default))
            assertEquals("ABCDEF0A", encode(data, true, BufferFactory.Default, BufferFactory.Default))
        }
        row("s3.3-odd-length", "odd-length", "1, 3, 5 and 7 digits are rejected, valid digits or not") {
            for (n in listOf(1, 3, 5, 7, 33)) rejects(ascii("a".repeat(n)), "odd length $n")
            for (n in listOf(1, 3, 5)) stringFormRejects("a".repeat(n), "odd length $n")
        }
        row(
            "s3.3-invalid-chars",
            "invalid-every-byte-every-nibble",
            "all 256 byte values in each of the two nibble positions, relative decode",
        ) {
            val valid = "0123456789abcdefABCDEF".map { it.code }.toSet()
            for (pos in 0..1) {
                for (b in 0..255) {
                    val text = ascii("00")
                    text[pos] = b.toByte()
                    val a = decode(text, BufferFactory.Default, BufferFactory.Default)
                    val m = decode(text, BufferFactory.managed(), BufferFactory.managed())
                    if (b in valid) {
                        if (a == null || m == null) fail("rejected hex digit 0x${b.toString(16)} at $pos")
                    } else if (a != null || m != null) {
                        fail("accepted byte 0x${b.toString(16)} at nibble $pos (default=${a != null}, managed=${m != null})")
                    }
                }
            }
        }
        row("s3.3-invalid-chars", "invalid-neighbours-of-the-ranges", "the characters either side of 0-9, A-F, a-f") {
            for (c in listOf('/', ':', '@', 'G', '`', 'g', '\u007F', '\u0080')) {
                rejects(ascii("0$c"), "'$c' as low nibble")
                rejects(ascii("${c}0"), "'$c' as high nibble")
            }
        }
        row(
            "s3.3-invalid-chars",
            "invalid-every-char-string-form",
            "UTF-16 chars as either nibble of fromHexString: all below U+0300, all whose low byte is a hex digit, a sample of the rest",
        ) {
            val valid = "0123456789abcdefABCDEF".toSet()
            val failures = mutableListOf<String>()
            // Every char below U+0300, every char whose LOW BYTE is a hex digit (the ones a char-to-byte truncation
            // would turn into a valid digit: U+0130 -> '0', U+0141 -> 'A'), and a stride-17 sample of the rest. Kept to
            // ~12k allocations so the row stays inside the 2 s per-test limit of the Kotlin/JS runner.
            for (code in 0..0xFFFF) {
                val c = code.toChar()
                if (c in valid) continue
                if (code >= 0x300 && (code and 0xFF).toChar() !in valid && code % 17 != 0) continue
                for (text in listOf("0$c", "${c}0")) {
                    val got =
                        try {
                            BufferFactory.Default.fromHexString(text)
                        } catch (
                            @Suppress("SwallowedException") e: IllegalArgumentException,
                        ) {
                            null
                        }
                    if (got != null) failures += "U+${code.toString(16)}"
                }
            }
            if (failures.isNotEmpty()) fail("fromHexString accepted ${failures.size} non-hex chars, first: ${failures.take(10)}")
        }
        row("s3.3-prefix-whitespace", "prefix-whitespace-sign", "0x prefix, spaces, separators, signs") {
            for (t in listOf("0x00", "0X00", "00 11", " 0011", "0011 ", "00:11", "00-11", "+000", "-000", "00\n", "0011\r\n", "\t00")) {
                rejects(ascii(t), "\"${t.map { it.code.toString(16) }}\"")
                stringFormRejects(t, "same text through the String form")
            }
        }
        row("round-trip", "round-trip-lengths", "lengths 0..40 through every buffer kind pair") {
            var seed = 777
            for (n in 0..40) {
                val data =
                    ByteArray(n) {
                        seed = seed * 1103515245 + 12345
                        (seed ushr 16).toByte()
                    }
                for (upper in listOf(false, true)) {
                    everyKind { label, sf, df ->
                        val enc = encode(data, upper, sf, df)
                        assertEquals(refHex(data, upper), enc, "encode n=$n [$label]")
                        assertContentEquals(data, decode(ascii(enc), sf, df), "decode n=$n [$label]")
                    }
                }
                val b = BufferFactory.Default.fromHexString(refHex(data, false))
                assertContentEquals(data, b.readByteArray(b.remaining()), "fromHexString n=$n")
            }
        }
        row("position", "position-semantics", "relative encode/decode advance both buffers; toHexString leaves the source where it was") {
            val src = BufferFactory.Default.allocate(8.bytes)
            src.writeBytes(hexBytes("01 02 03 04"))
            src.resetForRead()
            src.readByte()
            assertEquals("020304", src.toHexString())
            assertEquals(1, src.position())
            assertEquals("0203", src.toHexString(1, 2))
            assertEquals(1, src.position())
        }
        row("split", "split-windows", "an encoding decoded as two absolute windows cut at every even offset, and as two slices") {
            val data = ByteArray(30) { (it * 41 + 11).toByte() }
            val text = ascii(refHex(data, false))
            for ((sn, sf) in factories) {
                for ((dn, df) in factories) {
                    val src = sf.allocate((text.size + 4).bytes)
                    src.writeBytes(text)
                    src.resetForRead()
                    for (k in 0..text.size step 2) {
                        val dst = df.allocate((data.size + 1).bytes)
                        src.decodeHexInto(dst, 0, k)
                        src.decodeHexInto(dst, k, text.size - k)
                        dst.resetForRead()
                        assertContentEquals(data, dst.readByteArray(data.size), "window split $k [$sn->$dn]")
                    }
                    for (k in 0..text.size step 2) {
                        src.position(0)
                        val a = src.readBytes(k)
                        val b = src.readBytes(text.size - k)
                        val dst = df.allocate((data.size + 1).bytes)
                        a.decodeHexInto(dst)
                        b.decodeHexInto(dst)
                        dst.resetForRead()
                        assertContentEquals(data, dst.readByteArray(data.size), "slice split $k [$sn->$dn]")
                    }
                }
            }
        }
        table.gap(
            "streaming-state",
            "the codec is one-shot over a buffer window with no carried state; a cut between the two digits of one byte leaves an odd window, which is rejected (odd-length rows)",
        )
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
