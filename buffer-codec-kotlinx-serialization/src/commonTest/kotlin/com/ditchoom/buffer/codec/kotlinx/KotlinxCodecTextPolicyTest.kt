package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * The document's UTF-8 is judged by the buffer library's text policy, identically on every
 * platform: Strict fails with a typed cause, Lenient substitutes U+FFFD per the maximal-subpart
 * rule. The cases are the ill-formed shapes a platform decoder is most likely to disagree on.
 */
class KotlinxCodecTextPolicyTest {
    private val strict = Json.codec<String>(Utf8.Strict)
    private val lenient = Json.codec<String>(Utf8.Lenient)
    private val replacement = '�'

    private fun documentOf(vararg parts: Any): PlatformBuffer {
        val bytes = ArrayList<Int>()
        for (part in parts) {
            when (part) {
                is Int -> bytes.add(part)
                is IntArray -> part.forEach { bytes.add(it) }
                is String -> part.forEach { bytes.add(it.code) }
                else -> error("unsupported part $part")
            }
        }
        val buffer = BufferFactory.Default.allocate(bytes.size.bytes)
        bytes.forEach { buffer.writeByte(it.toByte()) }
        buffer.resetForRead()
        return buffer
    }

    private val illFormed =
        listOf(
            "overlong two-byte" to (intArrayOf(0xC0, 0xAF) to 2),
            "overlong three-byte" to (intArrayOf(0xE0, 0x80, 0x80) to 3),
            "lone continuation" to (intArrayOf(0x80) to 1),
            "truncated three-byte" to (intArrayOf(0xE2, 0x82) to 1),
            "encoded surrogate" to (intArrayOf(0xED, 0xA0, 0x80) to 3),
            "beyond U+10FFFF" to (intArrayOf(0xF4, 0x90, 0x80, 0x80) to 4),
            "invalid lead" to (intArrayOf(0xFF) to 1),
        )

    @Test
    fun strictRejectsEveryIllFormedShapeWithTheByteOffset() {
        for ((name, shape) in illFormed) {
            val failure =
                assertFailsWith<KotlinxDecodeException>(name) {
                    strict.decode(documentOf("\"ab", shape.first, "cd\""), DecodeContext.Empty)
                }
            val cause = assertIs<MalformedTextException.IllFormedBytes>(failure.cause, name)
            assertEquals(3, cause.byteOffset, name)
            assertEquals(0, failure.bufferPosition, name)
        }
    }

    @Test
    fun lenientSubstitutesPerTheMaximalSubpartRuleOnEveryPlatform() {
        for ((name, shape) in illFormed) {
            val expected = "ab" + replacement.toString().repeat(shape.second) + "cd"
            assertEquals(expected, lenient.decode(documentOf("\"ab", shape.first, "cd\""), DecodeContext.Empty), name)
        }
    }

    @Test
    fun aTruncatedSequenceBeforeTheClosingQuoteIsOneReplacement() {
        assertEquals("a$replacement", lenient.decode(documentOf("\"a", intArrayOf(0xE2, 0x82), "\""), DecodeContext.Empty))
    }

    @Test
    fun aSequenceStraddlingTheSegmentEdgeIsJudgedWhole() {
        // The first 8 KiB read ends inside the euro sign (E2 82 AC) at some padding; it must not
        // be judged in halves.
        for (padding in 0..4) {
            val lead = 8191 - padding
            val document = documentOf("\"" + "a".repeat(lead - 1), intArrayOf(0xE2, 0x82, 0xAC), "z".repeat(10), "\"")
            val expected = "a".repeat(lead - 1) + "€" + "z".repeat(10)
            assertEquals(expected, strict.decode(document, DecodeContext.Empty), "padding $padding")
        }
    }

    @Test
    fun aTruncatedSequenceAtTheSegmentEdgeIsIllFormedNotCompleted() {
        for (padding in 0..4) {
            val lead = 8191 - padding
            val prefix = "\"" + "a".repeat(lead - 1)
            val truncated = { documentOf(prefix, intArrayOf(0xE2, 0x82), "zz\"") }
            val failure = assertFailsWith<KotlinxDecodeException>("padding $padding") { strict.decode(truncated(), DecodeContext.Empty) }
            assertEquals(lead, assertIs<MalformedTextException.IllFormedBytes>(failure.cause).byteOffset, "padding $padding")
            assertEquals(
                "a".repeat(lead - 1) + replacement + "zz",
                lenient.decode(truncated(), DecodeContext.Empty),
                "padding $padding",
            )
        }
    }

    @Test
    fun illFormedBytesInALaterSegmentReportTheirOffsetInTheDocument() {
        val failure =
            assertFailsWith<KotlinxDecodeException> {
                strict.decode(documentOf("\"" + "a".repeat(20_000), intArrayOf(0x80), "\""), DecodeContext.Empty)
            }
        assertEquals(20_001, assertIs<MalformedTextException.IllFormedBytes>(failure.cause).byteOffset)
    }

    @Test
    fun wellFormedMultiByteTextIsUntouchedByEitherPolicy() {
        val text = "é世😀"
        assertEquals(text, strict.decode(strict.encodeToPlatformBuffer(text), DecodeContext.Empty))
        assertEquals(text, lenient.decode(lenient.encodeToPlatformBuffer(text), DecodeContext.Empty))
    }

    @Test
    fun strictRejectsAnUnpairedSurrogateOnEncodeWithTheIndexInTheDocument() {
        for (unpaired in listOf(Char(0xD800), Char(0xDC00))) {
            val value = "ab$unpaired" + "cd"
            val failure = assertFailsWith<KotlinxEncodeException> { strict.encodeToPlatformBuffer(value) }
            // The index is within the string being written: "ab?cd" holds it at 2.
            assertEquals(2, assertIs<MalformedTextException.UnpairedSurrogate>(failure.cause).charIndex)
        }
    }

    @Test
    fun strictEncodeWritesNothingWhenItRejects() {
        val destination = BufferFactory.Default.allocate(64.bytes)
        assertFailsWith<KotlinxEncodeException> { strict.encode(destination, "a" + Char(0xD800), EncodeContext.Empty) }
        assertEquals(0, destination.position())
    }

    @Test
    fun lenientEncodesAnUnpairedSurrogateAsTheReplacementCharacter() {
        for (unpaired in listOf(Char(0xD800), Char(0xDC00))) {
            val encoded = lenient.encodeToPlatformBuffer("ab$unpaired" + "cd")
            assertEquals("ab$replacement" + "cd", lenient.decode(encoded, DecodeContext.Empty))
        }
        val bytes = lenient.encodeToPlatformBuffer("a" + Char(0xD800))
        val expected = intArrayOf('"'.code, 'a'.code, 0xEF, 0xBF, 0xBD, '"'.code)
        assertEquals(expected.size, bytes.remaining())
        for (byte in expected) assertEquals(byte, bytes.readByte().toInt() and 0xFF)
    }
}
