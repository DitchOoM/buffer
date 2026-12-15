// Surrogate code units, UTF-8 lead bytes and window sizes are the subject under test; naming each
// literal would obscure the cases rather than clarify them.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The standing correctness matrix for UTF-8 text: every content kind at every length, in every
 * buffer kind, against a reference encoder written here with no shared code. The lengths straddle
 * the JVM's 512-char read window (511/512/513) and the short-string cutoffs (7/8, 15/16, 255/256/257);
 * the content places a surrogate pair across a window boundary and a lone surrogate in each position.
 * The benchmark twin is `Utf8TextMatrixBenchmark`; a change to text encode, decode or sizing has to
 * pass this matrix and be judged on that one.
 */
class Utf8TextMatrixTests {
    private val lengths = intArrayOf(0, 1, 7, 8, 15, 16, 27, 64, 255, 256, 257, 511, 512, 513, 1024, 65536)

    private val factories: List<Pair<String, BufferFactory>> =
        listOf(
            "default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    // Built from char codes: the Kotlin/JS compiler can rewrite an unpaired-surrogate literal to '?'.
    private val highSurrogate = Char(0xD83D)
    private val lowSurrogate = Char(0xDE00)

    private enum class Content {
        Ascii,
        Latin1,
        Cjk,
        Emoji,
        MixedStart,
        MixedMiddle,
        MixedEnd,
        LoneHigh,
        LoneLow,
        SplitPair,
    }

    // One branch per content kind: the matrix's data table, not logic.
    @Suppress("CyclomaticComplexMethod")
    private fun text(
        content: Content,
        length: Int,
    ): String {
        val chars = CharArray(length) { 'a' + (it % 26) }

        fun fill(unit: String) {
            for (i in chars.indices) chars[i] = unit[i % unit.length]
        }

        fun place(
            segment: String,
            at: Int,
        ) {
            for (k in segment.indices) if (at + k < length) chars[at + k] = segment[k]
        }
        val mixed = "é€😀"
        when (content) {
            Content.Ascii -> {}
            Content.Latin1 -> fill("ÄÖüßéñ")
            Content.Cjk -> fill("漢字かな")
            Content.Emoji -> fill("😀🚀")
            Content.MixedStart -> place(mixed, 0)
            Content.MixedMiddle -> place(mixed, length / 2)
            Content.MixedEnd -> place(mixed, maxOf(0, length - mixed.length))
            Content.LoneHigh -> if (length > 0) chars[length / 2] = highSurrogate
            Content.LoneLow -> if (length > 0) chars[length / 2] = lowSurrogate
            // A pair whose high half is the last char of a 512-char window, whatever the length.
            Content.SplitPair -> if (length > 512) place("😀", 511)
        }
        // A pair cut by the length is a lone surrogate the content did not ask for.
        val lone = content == Content.LoneHigh || content == Content.LoneLow
        if (length > 0 && !lone && chars[length - 1].isHighSurrogate()) {
            chars[length - 1] = 'x'
        }
        return chars.concatToString()
    }

    /** UTF-8 of [text], U+FFFD per unpaired surrogate, by plain code-point arithmetic. */
    private fun reference(text: String): ByteArray {
        val out = ArrayList<Byte>()

        fun put(cp: Int) {
            when {
                cp < 0x80 -> out.add(cp.toByte())
                cp < 0x800 -> {
                    out.add((0xC0 or (cp shr 6)).toByte())
                    out.add((0x80 or (cp and 0x3F)).toByte())
                }
                cp < 0x10000 -> {
                    out.add((0xE0 or (cp shr 12)).toByte())
                    out.add((0x80 or ((cp shr 6) and 0x3F)).toByte())
                    out.add((0x80 or (cp and 0x3F)).toByte())
                }
                else -> {
                    out.add((0xF0 or (cp shr 18)).toByte())
                    out.add((0x80 or ((cp shr 12) and 0x3F)).toByte())
                    out.add((0x80 or ((cp shr 6) and 0x3F)).toByte())
                    out.add((0x80 or (cp and 0x3F)).toByte())
                }
            }
        }
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                put(0x10000 + ((c.code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00))
                i += 2
            } else {
                put(if (c.isSurrogate()) 0xFFFD else c.code)
                i++
            }
        }
        return out.toByteArray()
    }

    private fun firstUnpaired(text: String): Int {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                i += 2
            } else if (c.isSurrogate()) {
                return i
            } else {
                i++
            }
        }
        return -1
    }

    private fun forEveryCell(check: (name: String, factory: BufferFactory, text: String, expected: ByteArray) -> Unit) {
        for (content in Content.entries) {
            for (length in lengths) {
                val text = text(content, length)
                val expected = reference(text)
                for ((kind, factory) in factories) check("$content/$length/$kind", factory, text, expected)
            }
        }
    }

    @Test
    fun lenientEncodeMatchesTheReferenceBytes() =
        forEveryCell { name, factory, text, expected ->
            val buffer = factory.allocate((expected.size + 8).bytes)
            buffer.writeText(text, Utf8.Lenient)
            assertEquals(expected.size, buffer.position(), "$name: bytes written")
            for (i in expected.indices) assertEquals(expected[i], buffer.get(i), "$name: byte $i")
        }

    @Test
    fun sizesMatchTheReferenceLength() =
        forEveryCell { name, _, text, expected ->
            assertEquals(expected.size, Utf8.Lenient.size(text), "$name: lenient size")
            if (firstUnpaired(text) < 0) {
                assertEquals(expected.size, Utf8.Strict.size(text), "$name: strict size")
                assertEquals(TextOutcome.Bytes(expected.size), Utf8.Checked.size(text), "$name: checked size")
            } else {
                assertFailsWith<MalformedTextException.UnpairedSurrogate>(name) { Utf8.Strict.size(text) }
                assertEquals(TextOutcome.Malformed(firstUnpaired(text)), Utf8.Checked.size(text), "$name: checked size")
            }
        }

    @Test
    fun strictAndCheckedEncodeAgreeWithLenientOrRejectAtomically() =
        forEveryCell { name, factory, text, expected ->
            val bad = firstUnpaired(text)
            val strict = factory.allocate((expected.size + 8).bytes)
            val checked = factory.allocate((expected.size + 8).bytes)
            if (bad < 0) {
                strict.writeText(text, Utf8.Strict)
                assertEquals(TextOutcome.Bytes(expected.size), checked.writeText(text, Utf8.Checked), name)
                assertEquals(expected.size, strict.position(), "$name: strict position")
                for (i in expected.indices) assertEquals(expected[i], strict.get(i), "$name: strict byte $i")
            } else {
                assertFailsWith<MalformedTextException.UnpairedSurrogate>(name) { strict.writeText(text, Utf8.Strict) }
                assertEquals(0, strict.position(), "$name: strict leaves the position")
                assertEquals(TextOutcome.Malformed(bad), checked.writeText(text, Utf8.Checked), name)
                assertEquals(0, checked.position(), "$name: checked leaves the position")
            }
        }

    @Test
    fun decodeRoundTripsTheReferenceBytes() =
        forEveryCell { name, factory, text, expected ->
            val buffer = factory.allocate((expected.size + 8).bytes)
            buffer.writeText(text, Utf8.Lenient)
            buffer.resetForRead()
            val decoded = buffer.readText(expected.size, Utf8.Lenient)
            // A lone surrogate comes back as U+FFFD; everything else comes back as it went in.
            val back = reference(decoded)
            assertEquals(expected.size, back.size, "$name: decoded length")
            assertTrue(expected.contentEquals(back), "$name: decoded text re-encodes to the same bytes")
            if (firstUnpaired(text) < 0) assertEquals(text, decoded, "$name: round trip")
        }

    @Test
    fun aFullWindowEndingInAHighSurrogateKeepsItsPair() {
        for (lead in intArrayOf(510, 511, 512, 1023, 1024)) {
            val text = "a".repeat(lead) + "😀" + "b".repeat(3)
            val expected = reference(text)
            for ((kind, factory) in factories) {
                val buffer = factory.allocate((expected.size + 8).bytes)
                buffer.writeText(text, Utf8.Lenient)
                assertEquals(expected.size, buffer.position(), "$kind/$lead")
                for (i in expected.indices) assertEquals(expected[i], buffer.get(i), "$kind/$lead: byte $i")
                assertEquals(expected.size, text.utf8Size(), "$kind/$lead: size")
            }
        }
    }
}
