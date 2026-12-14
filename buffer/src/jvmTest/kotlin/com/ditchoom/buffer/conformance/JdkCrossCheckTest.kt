package com.ditchoom.buffer.conformance

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.DecodedText
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.base64DecodedMaxLength
import com.ditchoom.buffer.base64EncodedLength
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.decodeBase64Into
import com.ditchoom.buffer.decodeHexInto
import com.ditchoom.buffer.encodeBase64Into
import com.ditchoom.buffer.encodeHexInto
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeBytes
import com.ditchoom.buffer.writeText
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CharsetEncoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.HexFormat
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The one real-tool cross-check, run once, on the JVM: the library against the JDK's own codecs on a fuzzed corpus.
 * `CharsetDecoder` with REPORT and REPLACE for UTF-8 (and UTF-16 streaming), `CharsetEncoder` for UTF-8 encode,
 * `java.util.Base64` and `java.util.HexFormat`.
 *
 * The library is held to the independent oracle ([Utf8Oracle]) first: a library result that disagrees with the oracle
 * fails the test. Every disagreement with the JDK is then written to `build/conformance/jdk-crosscheck.txt`, grouped by
 * kind with counts and first examples, and classified: a JDK result that is itself not the Unicode answer (a JDK
 * deviation), or a documented leniency of the library. An unclassified disagreement fails the test.
 */
class JdkCrossCheckTest {
    private val report = StringBuilder()
    private val counts = sortedMapOf<String, Int>()
    private val examples = mutableMapOf<String, MutableList<String>>()

    private fun note(
        kind: String,
        example: String,
    ) {
        counts[kind] = (counts[kind] ?: 0) + 1
        val list = examples.getOrPut(kind) { mutableListOf() }
        if (list.size < 4) list += example
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString(" ") { "%02X".format(it) }

    private fun hexChars(s: String) = s.map { "%04X".format(it.code) }.joinToString(" ")

    private val boundaryBytes =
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
            0xF7,
            0xF8,
            0xFC,
            0xFE,
            0xFF,
        )

    private fun fuzzBytes(
        rnd: Random,
        maxLen: Int,
    ): ByteArray {
        val n = rnd.nextInt(maxLen + 1)
        val out = ByteArray(n)
        val mode = rnd.nextInt(4)
        for (i in 0 until n) {
            out[i] =
                when (mode) {
                    0 -> rnd.nextInt(256).toByte()
                    1 -> boundaryBytes[rnd.nextInt(boundaryBytes.size)].toByte()
                    2 ->
                        if (rnd.nextInt(3) ==
                            0
                        ) {
                            boundaryBytes[rnd.nextInt(boundaryBytes.size)].toByte()
                        } else {
                            (0x80 + rnd.nextInt(64)).toByte()
                        }
                    else -> if (rnd.nextInt(5) == 0) rnd.nextInt(256).toByte() else "Aé€".toByteArray()[rnd.nextInt(5)]
                }
        }
        // splice in valid sequences so that mutations of valid text are covered
        if (n >= 4 && rnd.nextBoolean()) {
            val valid = String(Character.toChars(0x10000 + rnd.nextInt(0x1000))).toByteArray(StandardCharsets.UTF_8)
            System.arraycopy(valid, 0, out, rnd.nextInt(n - 3), 4)
        }
        return out
    }

    private fun jdkDecode(
        data: ByteArray,
        replace: Boolean,
    ): Pair<String?, Int> {
        val dec: CharsetDecoder =
            StandardCharsets.UTF_8.newDecoder().also {
                it.onMalformedInput(if (replace) CodingErrorAction.REPLACE else CodingErrorAction.REPORT)
                it.onUnmappableCharacter(if (replace) CodingErrorAction.REPLACE else CodingErrorAction.REPORT)
                if (replace) it.replaceWith("�")
            }
        val inBuf = ByteBuffer.wrap(data)
        val out = CharBuffer.allocate(data.size * 2 + 4)
        val r = dec.decode(inBuf, out, true)
        if (r.isError) return null to inBuf.position()
        val f = dec.flush(out)
        if (f.isError) return null to inBuf.position()
        out.flip()
        return out.toString() to -1
    }

    @Test
    fun utf8DecodeAgainstJdkCharsetDecoder() {
        val rnd = Random(20261213)
        val total = 300_000
        var libVsOracle = 0
        var strictDisagree = 0
        for (iter in 0 until total) {
            val data = fuzzBytes(rnd, 14)
            val oracle = Utf8Oracle.decode(data)
            val buf = BufferFactory.Default.allocate((data.size + 1).bytes)
            buf.writeBytes(data)
            buf.resetForRead()
            val lenient = buf.readText(data.size, Utf8.Lenient)
            if (lenient != oracle.text) {
                libVsOracle++
                note("LIB-vs-ORACLE lenient (BUG)", "${hex(data)} -> lib ${hexChars(lenient)} oracle ${hexChars(oracle.text)}")
            }
            buf.position(0)
            val checked = buf.readText(data.size, Utf8.Checked)
            val wantChecked = if (oracle.firstMalformed < 0) DecodedText.Text(oracle.text) else DecodedText.Malformed(oracle.firstMalformed)
            if (checked != wantChecked) {
                libVsOracle++
                note("LIB-vs-ORACLE checked (BUG)", "${hex(data)} -> lib $checked oracle $wantChecked")
            }
            // JDK REPLACE
            val (jdkText, _) = jdkDecode(data, replace = true)
            if (jdkText != lenient) {
                // classify: the JDK is not the Unicode answer when it differs from the oracle too
                val kind = if (jdkText != oracle.text) "JDK REPLACE deviates from Unicode maximal-subpart (lib = oracle)" else "UNEXPLAINED"
                note(kind, "${hex(data)} -> lib ${hexChars(lenient)} jdk ${hexChars(jdkText ?: "<null>")}")
            }
            // JDK REPORT: accept/reject, and where
            val (reported, jdkOffset) = jdkDecode(data, replace = false)
            val jdkRejects = reported == null
            val libRejects = oracle.firstMalformed >= 0
            if (jdkRejects != libRejects) {
                strictDisagree++
                note("STRICT accept/reject disagreement", "${hex(data)} lib rejects=$libRejects jdk rejects=$jdkRejects")
            } else if (jdkRejects && jdkOffset != oracle.firstMalformed) {
                note(
                    "STRICT first-malformed offset differs (JDK position vs lib)",
                    "${hex(data)} lib ${oracle.firstMalformed} jdk $jdkOffset",
                )
            }
            try {
                buf.position(0)
                buf.readText(data.size, Utf8.Strict)
                if (libRejects) note("LIB-vs-ORACLE strict accepted ill-formed (BUG)", hex(data))
            } catch (e: MalformedTextException.IllFormedBytes) {
                if (!libRejects ||
                    e.byteOffset != oracle.firstMalformed
                ) {
                    note("LIB-vs-ORACLE strict offset (BUG)", "${hex(data)} ${e.byteOffset} vs ${oracle.firstMalformed}")
                }
            }
        }
        report.appendLine(
            "utf8-decode: $total fuzzed byte strings; lib vs oracle mismatches=$libVsOracle; strict accept/reject disagreements with the JDK=$strictDisagree",
        )
        flush("utf8-decode")
        assertEquals(0, libVsOracle, "the library disagrees with the independent oracle")
        assertEquals(
            0,
            counts
                .filterKeys {
                    it.startsWith("LIB-vs-ORACLE") || it == "UNEXPLAINED" || it.startsWith("STRICT accept")
                }.values
                .sum(),
            counts.toString(),
        )
    }

    @Test
    fun utf8EncodeAgainstJdkCharsetEncoder() {
        val rnd = Random(777)
        val pool = listOf("A", "é", "€", "😀", "\uD800", "\uDC00", "\uDBFF", "\uDFFF", "퟿", "", "￿", "\u0000")
        var bad = 0
        repeat(100_000) {
            val sb = StringBuilder()
            repeat(rnd.nextInt(8)) { sb.append(pool[rnd.nextInt(pool.size)]) }
            val text = sb.toString()
            val enc: CharsetEncoder =
                StandardCharsets.UTF_8.newEncoder().also {
                    it.onMalformedInput(CodingErrorAction.REPLACE)
                    it.onUnmappableCharacter(CodingErrorAction.REPLACE)
                    it.replaceWith(byteArrayOf(0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte()))
                }
            val bb = enc.encode(CharBuffer.wrap(text))
            val jdk = ByteArray(bb.remaining()).also { bb.get(it) }
            val buf = BufferFactory.Default.allocate((text.length * 3 + 4).bytes)
            buf.writeText(text, Utf8.Lenient)
            val n = buf.position()
            buf.resetForRead()
            val lib = buf.readByteArray(n)
            if (!jdk.contentEquals(lib)) {
                bad++
                note("UTF-8 encode differs from CharsetEncoder(REPLACE with EF BF BD)", "${hexChars(text)} lib ${hex(lib)} jdk ${hex(jdk)}")
            }
            assertEquals(lib.size, Utf8.Lenient.size(text))
        }
        report.appendLine("utf8-encode: 100000 fuzzed strings (incl. lone surrogates); differences from CharsetEncoder=$bad")
        flush("utf8-encode")
        assertEquals(0, bad)
    }

    @Test
    fun base64AgainstJavaUtilBase64() {
        val rnd = Random(4648)
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/-_="
        val noise = " \t\r\n*\u0080ÿ\u0000%"
        var encodeDiff = 0
        // encode: must be identical to the JDK for every length, both alphabets, padded and not
        repeat(20_000) {
            val data = ByteArray(rnd.nextInt(60)).also { rnd.nextBytes(it) }
            for (url in listOf(false, true)) {
                for (padded in listOf(true, false)) {
                    var enc = if (url) Base64.getUrlEncoder() else Base64.getEncoder()
                    if (!padded) enc = enc.withoutPadding()
                    val want = enc.encodeToString(data)
                    val src = BufferFactory.Default.allocate((data.size + 1).bytes)
                    src.writeBytes(data)
                    src.resetForRead()
                    val dst = BufferFactory.Default.allocate((base64EncodedLength(data.size, padded) + 1).bytes)
                    src.encodeBase64Into(dst, urlSafe = url, padded = padded)
                    dst.resetForRead()
                    val got = String(dst.readByteArray(dst.limit()), StandardCharsets.ISO_8859_1).trimEnd('\u0000')
                    if (got != want) {
                        encodeDiff++
                        note("BASE64 encode differs from java.util.Base64", "${hex(data)} url=$url padded=$padded lib=$got jdk=$want")
                    }
                }
            }
        }
        // decode: fuzzed strings
        var decodeDisagree = 0
        val total = 400_000
        for (iter in 0 until total) {
            val n = rnd.nextInt(14)
            val sb = StringBuilder()
            repeat(n) {
                sb.append(if (rnd.nextInt(12) == 0) noise[rnd.nextInt(noise.length)] else alphabet[rnd.nextInt(alphabet.length)])
            }
            // half the time start from a real encoding and mutate one char
            if (rnd.nextBoolean()) {
                val data = ByteArray(rnd.nextInt(10)).also { rnd.nextBytes(it) }
                sb.setLength(0)
                sb.append(
                    if (rnd.nextBoolean()) {
                        Base64.getEncoder().encodeToString(
                            data,
                        )
                    } else {
                        Base64.getUrlEncoder().withoutPadding().encodeToString(data)
                    },
                )
                if (sb.isNotEmpty() &&
                    rnd.nextInt(3) == 0
                ) {
                    sb.setCharAt(rnd.nextInt(sb.length), (alphabet + noise)[rnd.nextInt(alphabet.length + noise.length)])
                }
            }
            val text = sb.toString()
            val bytes =
                text
                    .toByteArray(
                        StandardCharsets.ISO_8859_1,
                    ).let { if (text.any { it.code > 255 }) return@let ByteArray(0) else it }
            val lib: ByteArray? =
                try {
                    val src = BufferFactory.Default.allocate((bytes.size + 1).bytes)
                    src.writeBytes(bytes)
                    src.resetForRead()
                    val dst = BufferFactory.Default.allocate((base64DecodedMaxLength(bytes.size) + 1).bytes)
                    src.decodeBase64Into(dst)
                    val m = dst.position()
                    dst.resetForRead()
                    dst.readByteArray(m)
                } catch (e: IllegalArgumentException) {
                    null
                }

            fun jdk(d: Base64.Decoder): ByteArray? =
                try {
                    d.decode(bytes)
                } catch (e: IllegalArgumentException) {
                    null
                }
            val std = jdk(Base64.getDecoder())
            val urlDec = jdk(Base64.getUrlDecoder())
            val either = std ?: urlDec
            val mixed = text.any { it == '+' || it == '/' } && text.any { it == '-' || it == '_' }
            val agree = (lib == null && either == null) || (lib != null && either != null && lib.contentEquals(either))
            if (!agree) {
                decodeDisagree++
                val kind =
                    when {
                        mixed && lib != null && either == null -> "BASE64 lib accepts a mix of both alphabets in one string (documented)"
                        lib == null && either != null -> "BASE64 UNEXPLAINED: lib rejects what the JDK accepts"
                        lib != null && either == null -> "BASE64 UNEXPLAINED: lib accepts what the JDK rejects"
                        else -> "BASE64 UNEXPLAINED: different bytes"
                    }
                note(
                    kind,
                    "\"${text.map {
                        if (it.code in 32..126) {
                            it.toString()
                        } else {
                            "\\u%04X".format(
                                it.code,
                            )
                        }
                    }.joinToString("")}\" lib=${lib?.let { hex(it) }} jdkStd=${std?.let { hex(it) }} jdkUrl=${urlDec?.let { hex(it) }}",
                )
            }
        }
        report.appendLine(
            "base64: encode differences=$encodeDiff of 80000 encodings; decode disagreements with (JDK basic or url decoder)=$decodeDisagree of $total fuzzed strings",
        )
        flush("base64")
        assertEquals(0, encodeDiff)
        assertEquals(0, counts.filterKeys { it.contains("UNEXPLAINED") }.values.sum(), counts.toString())
    }

    @Test
    fun hexAgainstHexFormat() {
        val rnd = Random(16)
        val digits = "0123456789abcdefABCDEF"
        val noise = "gG xX-\n\u0000:@`/"
        var bad = 0
        repeat(200_000) {
            val n = rnd.nextInt(12)
            val sb = StringBuilder()
            repeat(n) { sb.append(if (rnd.nextInt(10) == 0) noise[rnd.nextInt(noise.length)] else digits[rnd.nextInt(digits.length)]) }
            val text = sb.toString()
            val bytes = text.toByteArray(StandardCharsets.ISO_8859_1)
            val jdk: ByteArray? =
                try {
                    HexFormat.of().parseHex(text)
                } catch (e: IllegalArgumentException) {
                    null
                }
            val lib: ByteArray? =
                try {
                    val src = BufferFactory.Default.allocate((bytes.size + 1).bytes)
                    src.writeBytes(bytes)
                    src.resetForRead()
                    val dst = BufferFactory.Default.allocate((bytes.size / 2 + 1).bytes)
                    src.decodeHexInto(dst)
                    val m = dst.position()
                    dst.resetForRead()
                    dst.readByteArray(m)
                } catch (e: IllegalArgumentException) {
                    null
                }
            if (!((jdk == null && lib == null) || (jdk != null && lib != null && jdk.contentEquals(lib)))) {
                bad++
                note("HEX decode differs from HexFormat.parseHex", "\"$text\" lib=${lib?.let { hex(it) }} jdk=${jdk?.let { hex(it) }}")
            }
            val data = ByteArray(rnd.nextInt(10)).also { rnd.nextBytes(it) }
            for (upper in listOf(false, true)) {
                val want = (if (upper) HexFormat.of().withUpperCase() else HexFormat.of()).formatHex(data)
                val src = BufferFactory.Default.allocate((data.size + 1).bytes)
                src.writeBytes(data)
                src.resetForRead()
                val dst = BufferFactory.Default.allocate((data.size * 2 + 1).bytes)
                src.encodeHexInto(dst, upper)
                dst.resetForRead()
                val got = String(dst.readByteArray(data.size * 2), StandardCharsets.ISO_8859_1)
                if (got != want) {
                    bad++
                    note("HEX encode differs from HexFormat.formatHex", "${hex(data)} upper=$upper lib=$got jdk=$want")
                }
            }
        }
        report.appendLine("hex: 200000 fuzzed strings and 400000 encodings; differences from HexFormat=$bad")
        flush("hex")
        assertEquals(0, bad)
    }

    private fun flush(name: String) {
        report.appendLine("-- disagreements by kind ($name) --")
        for ((kind, n) in counts) {
            report.appendLine("$n x $kind")
            for (ex in examples[kind].orEmpty()) report.appendLine("      e.g. $ex")
        }
        val dir = File("build/conformance")
        dir.mkdirs()
        File(dir, "jdk-crosscheck-$name.txt").writeText(report.toString())
        println(report.toString())
        assertTrue(true)
    }
}
