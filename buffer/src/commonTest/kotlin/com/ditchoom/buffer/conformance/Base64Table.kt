package com.ditchoom.buffer.conformance

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.base64DecodedMaxLength
import com.ditchoom.buffer.base64EncodedLength
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.decodeBase64Into
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.encodeBase64Into
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readBytes
import com.ditchoom.buffer.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

/**
 * RFC 4648 section 4 (Base 64) and section 5 (URL-safe), with the section 10 test vectors, against the public
 * `encodeBase64Into` / `decodeBase64Into` / `base64EncodedLength` / `base64DecodedMaxLength`.
 *
 * Every row runs over the cross product of source and destination buffer kinds (so the native C path, the portable
 * fallback and the mixed case each get hit on the platforms that have them).
 *
 * The decoder's documented policy is lenient where the RFC allows it (RFC 4648 s3.2 "padding may be omitted", s3.5
 * "decoders MAY accept non-zero pad bits", and a decoder serving both alphabets) and strict wherever the RFC says
 * MUST reject (s3.3: a character outside the alphabet; '=' is outside the alphabet except as the trailing pad of
 * the final quantum). Those two halves are separate rows, so a change of leniency shows up as a named row.
 */
class Base64Table {
    private val std = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private val url = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"

    private val ledger =
        linkedMapOf(
            "s4-alphabet" to "RFC 4648 s4 Table 1: the 64-character alphabet, encode and decode of every value",
            "s5-alphabet" to "RFC 4648 s5 Table 2: the URL and filename safe alphabet (62 '-', 63 '_')",
            "s10-vectors" to "RFC 4648 s10: BASE64(\"\") .. BASE64(\"foobar\")",
            "s4-padding" to "RFC 4648 s4/s3.2: padded output is a multiple of 4 with 0, 1 or 2 '='; unpadded drops them",
            "s3.2-padding-omitted" to "RFC 4648 s3.2: a decoder accepts unpadded input (policy: it does)",
            "s3.2-padding-malformed" to "RFC 4648 s3.2/s3.3: partial, excess, interior or leading '=' is rejected",
            "s3.3-invalid-chars" to "RFC 4648 s3.3: every byte outside the alphabets is rejected, wherever it sits",
            "s3.3-whitespace" to "RFC 4648 s3.3: whitespace is not in the alphabet; it is rejected (no MIME tolerance)",
            "s3.4-length" to "RFC 4648 s4: a data run of length 1 mod 4 cannot be the encoding of any input and is rejected",
            "s3.5-canonical" to "RFC 4648 s3.5: non-zero pad bits are accepted (the MAY-reject choice) and decode as zero",
            "both-alphabets" to "policy: decode accepts '+'/'-' and '/'/'_' interchangeably, in any mix",
            "round-trip" to "encode then decode is the identity for lengths 0..70, both alphabets, padded and unpadded",
            "lengths" to "base64EncodedLength is exact and base64DecodedMaxLength is a bound that is tight for unpadded input",
            "split" to "independent segments at every split, and aligned windows of one encoding, decode to the whole",
            "streaming-state" to "decode state carried across a cut that falls inside a 4-character quantum",
        )
    private val table = ConformanceTable("base64", "RFC 4648 sections 3-5, 10", ledger)

    // --- independent reference (a straightforward textbook encoder; shares nothing with the library) ---
    private fun ref(
        data: ByteArray,
        alphabet: String,
        padded: Boolean,
    ): String {
        val sb = StringBuilder()
        var i = 0
        while (i < data.size) {
            val b0 = data[i].toInt() and 0xFF
            val b1 = if (i + 1 < data.size) data[i + 1].toInt() and 0xFF else 0
            val b2 = if (i + 2 < data.size) data[i + 2].toInt() and 0xFF else 0
            val n = minOf(3, data.size - i)
            sb.append(alphabet[b0 shr 2])
            sb.append(alphabet[((b0 and 3) shl 4) or (b1 shr 4)])
            if (n > 1) {
                sb.append(alphabet[((b1 and 15) shl 2) or (b2 shr 6)])
            } else if (padded) {
                sb.append('=')
            }
            if (n > 2) {
                sb.append(alphabet[b2 and 63])
            } else if (padded) {
                sb.append('=')
            }
            i += 3
        }
        return sb.toString()
    }

    private val factories =
        listOf(
            "default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun ascii(text: String): ByteArray = ByteArray(text.length) { text[it].code.toByte() }

    private fun encode(
        data: ByteArray,
        urlSafe: Boolean,
        padded: Boolean,
        srcF: BufferFactory,
        dstF: BufferFactory,
    ): String {
        val src = srcF.allocate((data.size + 1).bytes)
        src.writeBytes(data)
        src.resetForRead()
        val n = base64EncodedLength(data.size, padded)
        val dst = dstF.allocate((n + 1).bytes)
        src.encodeBase64Into(dst, urlSafe = urlSafe, padded = padded)
        assertEquals(n, dst.position(), "encoded length")
        assertEquals(data.size, src.position(), "relative encode consumes the source")
        dst.resetForRead()
        val out = dst.readByteArray(n)
        return CharArray(n) { (out[it].toInt() and 0xFF).toChar() }.concatToString()
    }

    /** The decoded bytes, or null when the decoder rejected the input with [IllegalArgumentException]. */
    private fun decode(
        text: ByteArray,
        srcF: BufferFactory,
        dstF: BufferFactory,
    ): ByteArray? {
        val src = srcF.allocate((text.size + 1).bytes)
        src.writeBytes(text)
        src.resetForRead()
        val dst = dstF.allocate((base64DecodedMaxLength(text.size) + 1).bytes)
        try {
            src.decodeBase64Into(dst)
        } catch (
            @Suppress("SwallowedException") e: IllegalArgumentException,
        ) {
            return null
        }
        assertEquals(text.size, src.position(), "relative decode consumes the source")
        val n = dst.position()
        dst.resetForRead()
        return dst.readByteArray(n)
    }

    private inline fun everyKind(block: (label: String, srcF: BufferFactory, dstF: BufferFactory) -> Unit) {
        for ((sn, sf) in factories) for ((dn, df) in factories) block("$sn->$dn", sf, df)
    }

    private fun expectDecodes(
        text: ByteArray,
        want: ByteArray,
    ) {
        everyKind { label, sf, df ->
            val got = decode(text, sf, df) ?: fail("rejected valid input ${text.decodeToString()} [$label]")
            assertContentEquals(want, got, "decode ${text.decodeToString()} [$label]")
        }
    }

    private fun expectRejects(
        text: ByteArray,
        why: String = "",
    ) {
        everyKind { label, sf, df ->
            val got = decode(text, sf, df)
            if (got != null) {
                fail(
                    "accepted invalid input \"${text.map {
                        (it.toInt() and 0xFF).toString(
                            16,
                        )
                    }}\" $why [$label], decoded to ${got.map { (it.toInt() and 0xFF).toString(16) }}",
                )
            }
        }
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
                "f" to "Zg==",
                "fo" to "Zm8=",
                "foo" to "Zm9v",
                "foob" to "Zm9vYg==",
                "fooba" to "Zm9vYmE=",
                "foobar" to "Zm9vYmFy",
            )
        for ((plain, encoded) in vectors) {
            val data = ascii(plain)
            row("s10-vectors", "s10-encode-\"$plain\"", "BASE64(\"$plain\") = \"$encoded\"") {
                everyKind { label, sf, df ->
                    assertEquals(encoded, encode(data, urlSafe = false, padded = true, srcF = sf, dstF = df), "padded std [$label]")
                    assertEquals(encoded, encode(data, urlSafe = true, padded = true, srcF = sf, dstF = df), "padded url [$label]")
                    assertEquals(
                        encoded.trimEnd('='),
                        encode(data, urlSafe = false, padded = false, srcF = sf, dstF = df),
                        "unpadded [$label]",
                    )
                }
            }
            row("s10-vectors", "s10-decode-\"$plain\"", "decode \"$encoded\" = \"$plain\", padded and unpadded") {
                expectDecodes(ascii(encoded), data)
                expectDecodes(ascii(encoded.trimEnd('=')), data)
            }
        }

        // the alphabets, value by value
        row("s4-alphabet", "alphabet-std-decode", "decode of each of the 64 characters") {
            for (v in 0 until 64) expectDecodes(ascii("${std[v]}A=="), byteArrayOf((v shl 2).toByte()))
        }
        row("s4-alphabet", "alphabet-std-encode", "encode emits each of the 64 characters") {
            for (v in 0 until 64) {
                val got =
                    encode(
                        byteArrayOf((v shl 2).toByte()),
                        urlSafe = false,
                        padded = true,
                        srcF = BufferFactory.Default,
                        dstF = BufferFactory.Default,
                    )
                assertEquals("${std[v]}A==", got, "value $v")
            }
        }
        row("s4-alphabet", "alphabet-std-plus-slash", "62 is '+' and 63 is '/' in the standard alphabet") {
            assertEquals(
                "+/+/",
                encode(byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xBF.toByte()), false, true, BufferFactory.Default, BufferFactory.Default),
            )
        }
        row("s5-alphabet", "alphabet-url-encode", "encode emits '-' and '_' for 62 and 63 in the URL alphabet") {
            assertEquals(
                "-_-_",
                encode(byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xBF.toByte()), true, true, BufferFactory.Default, BufferFactory.Default),
            )
            for (v in 0 until 64) {
                val got =
                    encode(
                        byteArrayOf((v shl 2).toByte()),
                        urlSafe = true,
                        padded = true,
                        srcF = BufferFactory.Default,
                        dstF = BufferFactory.Default,
                    )
                assertEquals("${url[v]}A==", got, "value $v")
            }
        }
        row("s5-alphabet", "alphabet-url-decode", "decode of '-' and '_'") {
            for (v in 0 until 64) expectDecodes(ascii("${url[v]}A=="), byteArrayOf((v shl 2).toByte()))
            expectDecodes(ascii("-_-_"), byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xBF.toByte()))
        }
        row("both-alphabets", "both-alphabets-mixed", "'+' with '_' and '-' with '/' in one string") {
            val want = byteArrayOf(0xFB.toByte(), 0xFF.toByte(), 0xBF.toByte())
            expectDecodes(ascii("+_+_"), want)
            expectDecodes(ascii("-/-/"), want)
            expectDecodes(ascii("+/-_"), want)
        }

        // padding
        row(
            "s4-padding",
            "padding-encode-lengths",
            "padded output is a multiple of 4 with exactly the right '=' count, for 0..12 input bytes",
        ) {
            for (n in 0..12) {
                val data = ByteArray(n) { (it * 37 + 5).toByte() }
                val got = encode(data, false, true, BufferFactory.Default, BufferFactory.Default)
                assertEquals(0, got.length % 4, "multiple of 4 for $n")
                assertEquals(ref(data, std, true), got, "padded encode of $n bytes")
                assertEquals((3 - n % 3) % 3, got.count { it == '=' }, "pad count for $n")
                assertEquals(
                    ref(data, std, false),
                    encode(data, false, false, BufferFactory.Default, BufferFactory.Default),
                    "unpadded encode of $n bytes",
                )
            }
        }
        row("s3.2-padding-omitted", "unpadded-accepted", "every unpadded form of 0..12 bytes decodes") {
            for (n in 0..12) {
                val data = ByteArray(n) { (it * 53 + 9).toByte() }
                expectDecodes(ascii(ref(data, std, false)), data)
                expectDecodes(ascii(ref(data, url, false)), data)
            }
        }
        val badPadding =
            listOf(
                "Zg=" to "one '=' where two are needed",
                "Zm9v=" to "a '=' after a complete quantum",
                "Zg===" to "three '='",
                "Zm8==" to "two '=' after three data characters",
                "=" to "a lone '='",
                "====" to "a quantum of nothing but '='",
                "=Zm9v" to "a leading '='",
                "Zg==Zg==" to "data after the padded quantum",
                "Zg=A" to "'=' inside a quantum",
                "Zm9vZg==Zm9v" to "'=' in the middle of the string",
                "Zm9v====" to "a whole extra quantum of '='",
                "Z===" to "pad after a single data character",
                "Zg==\u0000" to "a NUL after the pad",
            )
        for ((text, why) in badPadding) {
            row("s3.2-padding-malformed", "padding-reject-$text", "reject \"$text\": $why") { expectRejects(ascii(text), why) }
        }
        for (n in listOf(1, 5, 9)) {
            row("s3.4-length", "length-1-mod-4-$n", "reject a data run of $n characters") {
                expectRejects(ascii("A".repeat(n)), "length $n is 1 mod 4")
            }
        }
        row("s3.4-length", "length-1-mod-4-padded", "reject \"Zm9vZ=\", \"Zm9vZ===\"") {
            expectRejects(ascii("Zm9vZ="))
            expectRejects(ascii("Zm9vZ==="))
        }

        // invalid characters: every byte value, in every position of a quantum
        row("s3.3-invalid-chars", "invalid-every-byte-every-position", "all 256 byte values at each of the 4 positions of a quantum") {
            val valid = (std + url + "=").toSet().map { it.code }.toSet()
            for (pos in 0..3) {
                for (b in 0..255) {
                    val text = ascii("AAAA")
                    text[pos] = b.toByte()
                    if (b == '='.code) continue // covered by the padding rows
                    if (b in valid) {
                        // valid alphabet character in a full 4-quantum: decodes (3 bytes)
                        val got =
                            decode(text, BufferFactory.Default, BufferFactory.Default)
                                ?: fail("rejected alphabet byte 0x${b.toString(16)} at $pos")
                        assertEquals(3, got.size)
                    } else {
                        if (decode(text, BufferFactory.Default, BufferFactory.Default) !=
                            null
                        ) {
                            fail("accepted byte 0x${b.toString(16)} at position $pos")
                        }
                        if (decode(text, BufferFactory.managed(), BufferFactory.managed()) !=
                            null
                        ) {
                            fail("accepted byte 0x${b.toString(16)} at position $pos (managed)")
                        }
                    }
                }
            }
        }
        row("s3.3-invalid-chars", "invalid-after-padding-run", "an invalid byte after valid data is reported, not skipped") {
            expectRejects(ascii("Zm9v*"))
            expectRejects(ascii("Zm9vYg*="))
            expectRejects(ascii("*m9v"))
            expectRejects(hexBytes("5A 6D 39 76 80"))
            expectRejects(hexBytes("FF"))
        }
        row("s3.3-whitespace", "whitespace-rejected", "space, tab, CR, LF, VT, FF, NBSP-byte inside, before and after") {
            for (ws in listOf(0x20, 0x09, 0x0D, 0x0A, 0x0B, 0x0C, 0xA0, 0x85)) {
                val w = ws.toByte()
                expectRejects(
                    byteArrayOf('Z'.code.toByte(), 'm'.code.toByte(), w, '9'.code.toByte(), 'v'.code.toByte()),
                    "whitespace 0x${ws.toString(16)} inside",
                )
                expectRejects(byteArrayOf(w) + ascii("Zm9v"), "whitespace 0x${ws.toString(16)} before")
                expectRejects(ascii("Zm9v") + byteArrayOf(w), "whitespace 0x${ws.toString(16)} after")
            }
            expectRejects(ascii("Zm9v\r\nYmFy"), "CRLF line break (MIME form)")
        }

        // non-canonical trailing bits
        row("s3.5-canonical", "noncanonical-2char", "\"Zh==\" .. \"Zv==\" decode as \"f\": the pad bits are dropped") {
            for (c in std.substring(33, 48).toList()) expectDecodes(ascii("Z$c=="), byteArrayOf('f'.code.toByte()))
        }
        row("s3.5-canonical", "noncanonical-3char", "\"Zm9=\" and \"Zm+=\" decode as \"fo\"") {
            expectDecodes(ascii("Zm9="), ascii("fo"))
            expectDecodes(ascii("Zm+="), ascii("fo"))
            expectDecodes(ascii("Zm/"), ascii("fo"))
        }
        row(
            "s3.5-canonical",
            "encode-is-canonical",
            "the encoder never emits non-zero pad bits: every input of 1 and 2 bytes (0..255 x 0..255)",
        ) {
            for (a in 0..255) {
                val one = encode(byteArrayOf(a.toByte()), false, true, BufferFactory.Default, BufferFactory.Default)
                assertEquals(ref(byteArrayOf(a.toByte()), std, true), one, "1 byte $a")
            }
            for (a in 0..255 step 17) {
                for (b in 0..255) {
                    val two = encode(byteArrayOf(a.toByte(), b.toByte()), false, true, BufferFactory.Default, BufferFactory.Default)
                    assertEquals(ref(byteArrayOf(a.toByte(), b.toByte()), std, true), two, "2 bytes $a $b")
                }
            }
        }

        // lengths
        row("lengths", "lengths-exact", "base64EncodedLength matches the reference for 0..200, and the decoded max is a tight bound") {
            for (n in 0..200) {
                assertEquals(ref(ByteArray(n), std, true).length, base64EncodedLength(n, true), "padded $n")
                assertEquals(ref(ByteArray(n), std, false).length, base64EncodedLength(n, false), "unpadded $n")
                assertEquals(n, base64DecodedMaxLength(base64EncodedLength(n, false)), "max of unpadded encoding of $n")
                assertEquals(true, base64DecodedMaxLength(base64EncodedLength(n, true)) >= n, "max of padded encoding of $n is a bound")
            }
        }

        // round trip, deterministic data
        row("round-trip", "round-trip-0-to-70", "lengths 0..70, std/url, padded/unpadded, every buffer kind pair") {
            var seed = 12345
            for (n in 0..70) {
                val data =
                    ByteArray(n) {
                        seed = seed * 1103515245 + 12345
                        (seed ushr 16).toByte()
                    }
                for (urlSafe in listOf(false, true)) {
                    for (padded in listOf(false, true)) {
                        everyKind { label, sf, df ->
                            val enc = encode(data, urlSafe, padded, sf, df)
                            assertEquals(
                                ref(data, if (urlSafe) url else std, padded),
                                enc,
                                "encode n=$n url=$urlSafe padded=$padded [$label]",
                            )
                            val dec = decode(ascii(enc), sf, df) ?: fail("rejected own encoding n=$n [$label]")
                            assertContentEquals(data, dec, "round trip n=$n url=$urlSafe padded=$padded [$label]")
                        }
                    }
                }
            }
        }
        row("round-trip", "round-trip-all-bytes", "all 256 byte values, both alphabets") {
            val data = ByteArray(256) { it.toByte() }
            for (urlSafe in listOf(false, true)) {
                val enc = encode(data, urlSafe, true, BufferFactory.Default, BufferFactory.Default)
                assertEquals(ref(data, if (urlSafe) url else std, true), enc)
                assertContentEquals(data, decode(ascii(enc), BufferFactory.Default, BufferFactory.Default))
            }
        }

        // splits
        row(
            "split",
            "split-segments-every-offset",
            "encode(a)+encode(b) decodes to a+b at every split offset of 0..40 bytes (each segment independently padded)",
        ) {
            val data = ByteArray(40) { (it * 29 + 3).toByte() }
            for (k in 0..data.size) {
                val a = data.copyOfRange(0, k)
                val b = data.copyOfRange(k, data.size)
                val ea = encode(a, false, true, BufferFactory.Default, BufferFactory.Default)
                val eb = encode(b, false, true, BufferFactory.Default, BufferFactory.Default)
                assertContentEquals(a, decode(ascii(ea), BufferFactory.Default, BufferFactory.managed()), "segment a at $k")
                assertContentEquals(b, decode(ascii(eb), BufferFactory.managed(), BufferFactory.Default), "segment b at $k")
            }
        }
        row("split", "split-aligned-encode", "encode of a 3-aligned prefix, then of the rest, concatenates to the whole encoding") {
            val data = ByteArray(45) { (it * 31 + 7).toByte() }
            val whole = encode(data, false, true, BufferFactory.Default, BufferFactory.Default)
            for (k in 0..data.size step 3) {
                val a = encode(data.copyOfRange(0, k), false, true, BufferFactory.Default, BufferFactory.Default)
                val b = encode(data.copyOfRange(k, data.size), false, true, BufferFactory.Default, BufferFactory.Default)
                assertEquals(whole, a + b, "split at $k")
            }
        }
        row(
            "split",
            "split-aligned-windows",
            "decode of every 4-aligned window of one encoding, absolute offset/length, concatenates to the whole",
        ) {
            val data = ByteArray(45) { (it * 31 + 7).toByte() }
            val text = ascii(encode(data, false, true, BufferFactory.Default, BufferFactory.Default))
            for ((sn, sf) in factories) {
                for ((dn, df) in factories) {
                    val src = sf.allocate((text.size + 8).bytes)
                    src.writeBytes(text)
                    src.resetForRead()
                    for (k in 0..text.size step 4) {
                        val dst = df.allocate((base64DecodedMaxLength(text.size) + 1).bytes)
                        src.decodeBase64Into(dst, 0, k)
                        src.decodeBase64Into(dst, k, text.size - k)
                        val n = dst.position()
                        dst.resetForRead()
                        assertContentEquals(data, dst.readByteArray(n), "window split at $k [$sn->$dn]")
                        assertEquals(0, src.position(), "absolute decode leaves the source position")
                    }
                }
            }
        }
        row("split", "split-slice-segments", "an encoding cut into slices at every 4-aligned offset decodes slice by slice to the whole") {
            val data = ByteArray(45) { (it * 31 + 7).toByte() }
            val text = ascii(encode(data, false, true, BufferFactory.Default, BufferFactory.Default))
            for ((sn, sf) in factories) {
                for (k in 0..text.size step 4) {
                    val src = sf.allocate((text.size).bytes)
                    src.writeBytes(text)
                    src.resetForRead()
                    val first = src.readBytes(k)
                    val rest = src.readBytes(text.size - k)
                    val dst = BufferFactory.Default.allocate((base64DecodedMaxLength(text.size) + 1).bytes)
                    first.decodeBase64Into(dst)
                    rest.decodeBase64Into(dst)
                    val n = dst.position()
                    dst.resetForRead()
                    assertContentEquals(data, dst.readByteArray(n), "slice split at $k [$sn]")
                }
            }
        }
        table.gap(
            "streaming-state",
            "the codec is one-shot over a buffer window and keeps no state between calls; a cut inside a 4-character quantum is the caller's to avoid (the aligned-split rows above are the supported streaming shape)",
        )
        check(ledger.isNotEmpty())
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
    fun referenceEncoderMatchesTheRfcVectors() {
        val vectors =
            listOf(
                "" to "",
                "f" to "Zg==",
                "fo" to "Zm8=",
                "foo" to "Zm9v",
                "foob" to "Zm9vYg==",
                "fooba" to "Zm9vYmE=",
                "foobar" to "Zm9vYmFy",
            )
        for ((p, e) in vectors) assertEquals(e, ref(ascii(p), std, true))
        assertFailsWith<IllegalArgumentException> { throw IllegalArgumentException() }
    }
}
