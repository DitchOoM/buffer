// Surrogate code units (0xD800..0xDFFF) and other UTF-16 boundary literals are the subject under
// test; naming each would obscure the cases rather than clarify them.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Pins the invalid-UTF-16 contract of the native `writeText` path: an unpaired surrogate is written as U+FFFD
 * (EF BF BD), exactly the bytes the common substituting encoder and the JS, WASM and Apple buffers write.
 *
 * This replaces the contract PR #281 pinned (a string with a lone surrogate was a bounds-safe no-op: nothing written,
 * position unchanged), which was only a side effect of simdutf's validating transcoder giving up. Well-formed text
 * still takes the one-pass simdutf path; only a string with an unpaired surrogate is repaired first
 * (`to_well_formed_utf16le`), so the bounds check is made on the exact repaired length, never on simdutf's estimate.
 *
 * Kept in linuxTest because the outcome is platform-specific: JVM charset encoders throw MalformedInputException.
 */
class WriteStringLoneSurrogateTest {
    private val loneHigh = "\uD800"
    private val loneLow = "\uDC00"
    private val emojiPair = "\uD83D\uDE00" // 4 UTF-8 bytes
    private val replacement = "\uFFFD"

    private fun encoded(
        text: String,
        capacity: Int = 512,
    ): String =
        NativeBuffer.allocate(capacity).use { buffer ->
            buffer.writeText(text, Utf8.Lenient)
            val written = buffer.position()
            buffer.resetForRead()
            buffer.readText(written)
        }

    @Test
    fun loneHighSurrogateBecomesReplacement() {
        NativeBuffer.allocate(8).use { buffer ->
            buffer.writeText(loneHigh, Utf8.Lenient)
            assertEquals(3, buffer.position(), "lone high surrogate encodes as U+FFFD (3 bytes)")
        }
        assertEquals(replacement, encoded(loneHigh))
    }

    @Test
    fun loneLowSurrogateBecomesReplacement() {
        assertEquals(replacement, encoded(loneLow))
    }

    @Test
    fun loneSurrogateAfterValidPrefixKeepsThePrefix() {
        assertEquals("AB$replacement", encoded("AB$loneHigh"))
    }

    @Test
    fun loneSurrogateInLongStringIsReplacedInPlace() {
        // Long enough to leave the scalar tail and exercise the SIMD block path of both the length and the converter.
        val text = "a".repeat(64) + loneHigh + "b".repeat(64)
        assertEquals("a".repeat(64) + replacement + "b".repeat(64), encoded(text))
    }

    @Test
    fun reversedPairIsTwoReplacements() {
        assertEquals(replacement + replacement, encoded("\uDE00\uD83D"))
    }

    @Test
    fun repairedLengthIsBoundsChecked() {
        // One lone surrogate repairs to 3 bytes, which do not fit in 2: a typed overflow, nothing written.
        NativeBuffer.allocate(2).use { buffer ->
            assertFailsWith<BufferOverflowException> { buffer.writeText(loneHigh, Utf8.Lenient) }
            assertEquals(0, buffer.position(), "a write that does not fit must not advance position")
        }
    }

    @Test
    fun validSurrogatePairRoundTrips() {
        NativeBuffer.allocate(8).use { buffer ->
            buffer.writeText(emojiPair, Utf8.Lenient)
            assertEquals(4, buffer.position(), "surrogate pair must encode to 4 UTF-8 bytes")
            buffer.resetForRead()
            assertEquals(emojiPair, buffer.readText(4).toString())
        }
    }

    @Test
    fun sliceLoneSurrogateBecomesReplacement() {
        NativeBuffer.allocate(8).use { buffer ->
            val slice = buffer.slice()
            slice.writeText(loneHigh, Utf8.Lenient)
            assertEquals(3, slice.position(), "slice: lone surrogate encodes as U+FFFD (3 bytes)")
            slice.resetForRead()
            assertEquals(replacement, slice.readText(3))
        }
    }

    @Test
    fun sliceRepairedLengthIsBoundsChecked() {
        NativeBuffer.allocate(2).use { buffer ->
            val slice = buffer.slice()
            assertFailsWith<BufferOverflowException> { slice.writeText(loneHigh, Utf8.Lenient) }
            assertEquals(0, slice.position())
        }
    }

    @Test
    fun sliceValidSurrogatePairRoundTrips() {
        NativeBuffer.allocate(8).use { buffer ->
            val slice = buffer.slice()
            slice.writeText(emojiPair, Utf8.Lenient)
            assertEquals(4, slice.position(), "slice: surrogate pair must encode to 4 UTF-8 bytes")
            slice.resetForRead()
            assertEquals(emojiPair, slice.readText(4))
        }
    }
}
