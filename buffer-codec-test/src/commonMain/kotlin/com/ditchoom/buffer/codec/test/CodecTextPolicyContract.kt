package com.ditchoom.buffer.codec.test

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.FluentTextPolicy
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.encodeToPlatformBuffer

/** A document whose text position holds raw bytes, and where those bytes start in it. */
class RawDocument(
    val buffer: ReadBuffer,
    /** Offset into [buffer] of the first byte the contract put in the text position. */
    val textOffset: Int,
)

/**
 * The conformance suite every format adapter's [Codec] runs to show it honours a
 * [com.ditchoom.buffer.FluentTextPolicy] exactly, at one place a string can sit in its values
 * (a field, a map key, a list element, an inline value, a nested or polymorphic field, ...).
 * One instance per place; run [verify] on every platform the adapter ships.
 *
 * The suite knows nothing about the format: quoting, escaping and framing live in the adapter's
 * [build], [textOf] and [rawDocument]. It asserts, against the same inputs on every platform:
 *
 * Encode
 * - [Utf8.Strict] rejects an unpaired surrogate (a lone high, a lone low, a reversed pair, one
 *   ending the text) with an [EncodeException] caused by [MalformedTextException.UnpairedSurrogate]
 *   and leaves the destination's position where it was.
 * - [Utf8.Lenient] writes exactly the bytes of the same value with U+FFFD in each surrogate's place,
 *   `EF BF BD` and never `?`, the same on every platform.
 * - A valid pair (an emoji) is written identically under both and round-trips.
 *
 * Decode
 * - [Utf8.Strict] rejects ill-formed UTF-8 (overlong two- and three-byte forms, a lone
 *   continuation, a truncated sequence, an encoded surrogate, beyond U+10FFFF, an invalid lead) with
 *   a [DecodeException] caused by [MalformedTextException.IllFormedBytes] at the offset of the
 *   ill-formed subsequence's first byte.
 * - [Utf8.Lenient] decodes it with one U+FFFD per WHATWG maximal subpart.
 * - Well-formed multi-byte text decodes intact, including a sequence that crosses each of
 *   [segmentEdges], and an ill-formed one that crosses it is judged whole.
 *
 * @param name where in the value the text sits, for failure messages.
 * @param codecFor the adapter's codec under a policy.
 * @param build a value holding exactly [String] at the place under test.
 * @param textOf the string a value holds at that place.
 * @param rawDocument a document whose text there is the given UTF-8 bytes, unescaped as they are.
 * @param segmentEdges byte offsets in a document where the adapter's decoder splits its input
 *   (kotlinx-io: 8192), so sequences are cut across them.
 */
class CodecTextPolicyContract<T>(
    private val name: String,
    private val codecFor: (FluentTextPolicy) -> Codec<T>,
    private val build: (String) -> T,
    private val textOf: (T) -> String,
    private val rawDocument: (IntArray) -> RawDocument,
    private val segmentEdges: List<Int> = emptyList(),
) {
    fun verify() {
        verifyEncode()
        verifyDecode()
    }

    private fun verifyEncode() {
        for ((shape, text) in UNPAIRED) {
            strictRejects(shape, text)
            val expected = bytes(Utf8.Lenient, build(substituted(text)))
            assertSame("$name / $shape: lenient bytes", expected, bytes(Utf8.Lenient, build(text)))
            assertSame("$name / $shape: strict agrees on the substituted text", expected, bytes(Utf8.Strict, build(substituted(text))))
            val written = bytes(Utf8.Lenient, build(text))
            assertSame(
                "$name / $shape: one EF BF BD per unpaired surrogate",
                substituted(text).count {
                    it == '\uFFFD'
                },
                countOf(written, REPLACEMENT_BYTES),
            )
        }
        for (policy in listOf(Utf8.Strict, Utf8.Lenient)) {
            val emoji = build(EMOJI_TEXT)
            val codec = codecFor(policy)
            assertSame("$name: valid pair under $policy", bytes(Utf8.Lenient, emoji), bytes(policy, emoji))
            assertSame(
                "$name: valid pair round trip",
                EMOJI_TEXT,
                textOf(codec.decode(codec.encodeToPlatformBuffer(emoji), DecodeContext.Empty)),
            )
        }
    }

    private fun strictRejects(
        shape: String,
        text: String,
    ) {
        val destination = BufferFactory.Default.allocate(DESTINATION_BYTES.bytes)
        destination.writeByte(0)
        val failure =
            try {
                codecFor(Utf8.Strict).encode(destination, build(text), EncodeContext.Empty)
                null
            } catch (rejected: EncodeException) {
                rejected
            }
        if (failure == null) throw AssertionError("$name / $shape: strict wrote an unpaired surrogate")
        if (failure.cause !is MalformedTextException.UnpairedSurrogate) {
            throw AssertionError("$name / $shape: cause was ${failure.cause}, not an UnpairedSurrogate")
        }
        assertSame("$name / $shape: nothing written", 1, destination.position())
    }

    private fun verifyDecode() {
        for (shape in ILL_FORMED) {
            for (padding in listOf(0, 1, 5)) {
                decodesIllFormed(shape, content(padding, shape.bytes), padding)
            }
        }
        val euro = intArrayOf(0xE2, 0x82, 0xAC)
        val truncated = intArrayOf(0xE2, 0x82)
        for (edge in segmentEdges) {
            for (back in 1..MAX_SEQUENCE) {
                val padding = edge - rawDocument(IntArray(0)).textOffset - back
                if (padding < 0) continue
                val wellFormed = content(padding, euro)
                assertSame("$name: euro across edge $edge (-$back)", "a".repeat(padding) + "€" + SUFFIX, strictText(wellFormed))
                decodesIllFormed(Shape("truncated across edge $edge (-$back)", truncated, 1), content(padding, truncated), padding)
            }
        }
        val multiByte = "é世😀"
        val codec = codecFor(Utf8.Strict)
        assertSame(
            "$name: multi-byte round trip",
            multiByte,
            textOf(codec.decode(codec.encodeToPlatformBuffer(build(multiByte)), DecodeContext.Empty)),
        )
    }

    private fun decodesIllFormed(
        shape: Shape,
        content: IntArray,
        padding: Int,
    ) {
        val document = rawDocument(content)
        val failure =
            try {
                codecFor(Utf8.Strict).decode(document.buffer, DecodeContext.Empty)
                null
            } catch (rejected: DecodeException) {
                rejected
            }
        if (failure == null) throw AssertionError("$name / ${shape.name} +$padding: strict decoded ill-formed bytes")
        val cause = failure.cause
        if (cause !is MalformedTextException.IllFormedBytes) throw AssertionError("$name / ${shape.name} +$padding: cause was $cause")
        assertSame("$name / ${shape.name} +$padding: offset", document.textOffset + padding, cause.byteOffset)
        val lenient = rawDocument(content)
        assertSame(
            "$name / ${shape.name} +$padding: lenient text",
            "a".repeat(padding) + REPLACEMENT.repeat(shape.replacements) + SUFFIX,
            codecFor(Utf8.Lenient).let { textOf(it.decode(lenient.buffer, DecodeContext.Empty)) },
        )
    }

    private fun strictText(content: IntArray): String =
        textOf(codecFor(Utf8.Strict).decode(rawDocument(content).buffer, DecodeContext.Empty))

    private fun content(
        padding: Int,
        shape: IntArray,
    ): IntArray = IntArray(padding) { 'a'.code } + shape + SUFFIX.map { it.code }.toIntArray()

    private fun bytes(
        policy: FluentTextPolicy,
        value: T,
    ): List<Int> {
        val buffer = codecFor(policy).encodeToPlatformBuffer(value)
        return List(buffer.remaining()) { buffer.readByte().toInt() and BYTE_MASK }
    }

    /** [text] with each unpaired surrogate replaced by U+FFFD and valid pairs kept. */
    private fun substituted(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            if (ch.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                out.append(ch).append(text[i + 1])
                i++
            } else {
                out.append(if (ch.isSurrogate()) REPLACEMENT else ch.toString())
            }
            i++
        }
        return out.toString()
    }

    private class Shape(
        val name: String,
        val bytes: IntArray,
        /** U+FFFD count Lenient substitutes: one per maximal subpart. */
        val replacements: Int,
    )

    private fun assertSame(
        what: String,
        expected: Any?,
        actual: Any?,
    ) {
        if (expected != actual) throw AssertionError("$what: expected $expected but was $actual")
    }

    private fun countOf(
        haystack: List<Int>,
        needle: List<Int>,
    ): Int = haystack.windowed(needle.size).count { it == needle }

    private companion object {
        const val REPLACEMENT = "�"
        const val EMOJI_TEXT = "a😀b"
        const val SUFFIX = "cd"
        const val DESTINATION_BYTES = 4096
        const val BYTE_MASK = 0xFF
        const val MAX_SEQUENCE = 3
        val REPLACEMENT_BYTES = listOf(0xEF, 0xBF, 0xBD)

        // Built from char codes: Kotlin/JS can compile a lone-surrogate literal to "?" depending on cache state.
        private val HIGH = 0xD800.toChar()
        private val LOW = 0xDC00.toChar()

        val UNPAIRED =
            listOf(
                "lone high" to "a${HIGH}b",
                "lone low" to "a${LOW}b",
                "reversed pair" to "a$LOW${HIGH}b",
                "trailing high" to "ab$HIGH",
            )

        val ILL_FORMED =
            listOf(
                Shape("overlong two-byte", intArrayOf(0xC0, 0xAF), 2),
                Shape("overlong three-byte", intArrayOf(0xE0, 0x80, 0x80), 3),
                Shape("lone continuation", intArrayOf(0x80), 1),
                Shape("truncated three-byte", intArrayOf(0xE2, 0x82), 1),
                Shape("encoded surrogate", intArrayOf(0xED, 0xA0, 0x80), 3),
                Shape("beyond U+10FFFF", intArrayOf(0xF4, 0x90, 0x80, 0x80), 4),
                Shape("invalid lead", intArrayOf(0xFF), 1),
            )
    }
}
