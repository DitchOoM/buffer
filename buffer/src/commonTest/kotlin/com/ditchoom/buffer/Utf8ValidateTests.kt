// UTF-8 byte patterns are the subject under test; naming each literal would obscure the cases.
@file:Suppress("MagicNumber")
@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * [Utf8Window.firstMalformedOffset] over a buffer and the incremental [Utf8Window.validate] must agree with the
 * reference decoder's offset on every input, on the heap and on the platform's default (direct/native) buffer, and
 * a stream cut at any byte must reach the same verdict as the whole.
 */
class Utf8ValidateTests {
    private fun heap(data: ByteArray): PlatformBuffer =
        BufferFactory.managed().allocate(maxOf(data.size, 1).bytes).apply {
            writeBytes(data)
            resetForRead()
        }

    private fun native(data: ByteArray): PlatformBuffer =
        BufferFactory.Default.allocate(maxOf(data.size, 1).bytes).apply {
            writeBytes(data)
            resetForRead()
        }

    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private fun checkAgainstReference(data: ByteArray) {
        val expected = Utf8TextDecoder.firstMalformedOffset(data, 0, data.size)
        for (buffer in listOf(heap(data), native(data))) {
            assertEquals(expected, Utf8Window.firstMalformedOffset(buffer, 0, data.size), data.toList().toString())
            assertEquals(0, buffer.position(), "validation does not move the position")
        }
    }

    /** Verdict of validating [data] in chunks cut at [cuts], carrying state. */
    private fun chunked(
        data: ByteArray,
        buffer: ReadBuffer,
        cuts: List<Int>,
    ): Int {
        var state: Utf8Progress.Valid = Utf8Progress.Valid.Start
        var at = 0
        for (cut in cuts + data.size) {
            when (val r = Utf8Window.validate(buffer, at, cut - at, state)) {
                is Utf8Progress.Valid -> state = r
                is Utf8Progress.Malformed -> return at + r.at
            }
            at = cut
        }
        return if (state.isBoundary) Utf8Window.WELL_FORMED else data.size - state.pendingBytes
    }

    @Test
    fun curatedVectors() {
        val vectors =
            listOf(
                bytes(),
                bytes(0x41),
                bytes(0x41, 0xE2, 0x82, 0xAC),
                bytes(0xC3, 0xA9),
                bytes(0xF0, 0x9F, 0x98, 0x80),
                bytes(0xED, 0x9F, 0xBF),
                bytes(0xF4, 0x8F, 0xBF, 0xBF),
                bytes(0xC3), // truncated
                bytes(0xE2, 0x82), // truncated
                bytes(0xF0, 0x9F, 0x98), // truncated
                bytes(0x80), // stray continuation
                bytes(0xC0, 0x80), // overlong
                bytes(0xC1, 0xBF), // overlong
                bytes(0xE0, 0x80, 0x80), // overlong 3
                bytes(0xE0, 0x9F, 0xBF), // overlong 3
                bytes(0xED, 0xA0, 0x80), // surrogate
                bytes(0xF0, 0x80, 0x80, 0x80), // overlong 4
                bytes(0xF0, 0x8F, 0xBF, 0xBF), // overlong 4
                bytes(0xF4, 0x90, 0x80, 0x80), // above 10FFFF
                bytes(0xF5, 0x80, 0x80, 0x80),
                bytes(0xFF),
                bytes(0xC3, 0x28), // bad continuation
                bytes(0xE2, 0x28, 0xA1),
                bytes(0xE2, 0x82, 0x28),
                bytes(0xF0, 0x9F, 0x28, 0x80),
                bytes(0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0xC3), // past a word, then truncated
                bytes(0x41, 0x42, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49, 0x80),
            )
        vectors.forEach { checkAgainstReference(it) }
    }

    @Test
    fun asciiRunsOfEveryLengthWithABadByteAtEveryPosition() {
        for (n in 0..70) {
            val ascii = ByteArray(n) { 0x61 }
            checkAgainstReference(ascii)
            for (bad in 0 until n) {
                val data = ascii.copyOf()
                data[bad] = 0xFF.toByte()
                checkAgainstReference(data)
                data[bad] = 0xC3.toByte() // lead with no continuation
                checkAgainstReference(data)
            }
        }
    }

    @Test
    fun randomBytesAgreeWithTheReference() {
        var seed = 12345L

        fun next(): Int {
            seed = seed * 6364136223846793005L + 1442695040888963407L
            return (seed ushr 33).toInt()
        }
        repeat(3000) {
            val n = next() % 40
            // Weighted toward ASCII and UTF-8 lead/continuation bytes so valid and near-valid inputs are common.
            val data =
                ByteArray(n) {
                    when (next() % 6) {
                        0, 1 -> 0x30 + next() % 40
                        2 -> 0xC2 + next() % 30
                        3 -> 0x80 + next() % 64
                        4 -> 0xE0 + next() % 16
                        else -> next() and 0xFF
                    }.toByte()
                }
            checkAgainstReference(data)
        }
    }

    @Test
    fun validTextCutAtEveryByteReachesTheSameVerdictAsTheWhole() {
        val text = "ascii only, then é, then 日本語, then 😀 and 𐍈, end."
        val data = text.encodeToByteArray()
        for (buffer in listOf(heap(data), native(data))) {
            for (cut in 0..data.size) {
                assertEquals(Utf8Window.WELL_FORMED, chunked(data, buffer, listOf(cut)), "cut at $cut")
            }
            // Three cuts inside a 4-byte character.
            val emoji = text.encodeToByteArray().indexOfFirst { it == 0xF0.toByte() }
            assertEquals(Utf8Window.WELL_FORMED, chunked(data, buffer, listOf(emoji + 1, emoji + 2, emoji + 3)))
        }
    }

    @Test
    fun malformedInputCutAtEveryByteReportsTheSameOffsetAsTheWhole() {
        val inputs =
            listOf(
                bytes(0x61, 0xE2, 0x82, 0x28, 0x62), // bad third byte
                bytes(0x61, 0xF0, 0x9F, 0x98, 0x28), // bad fourth byte
                bytes(0xED, 0xA0, 0x80, 0x61), // surrogate
                bytes(0xE0, 0x80, 0x80), // overlong
                bytes(0xF4, 0x90, 0x80, 0x80), // above 10FFFF
                bytes(0x61, 0x62, 0xC3), // truncated at the end
            )
        for (data in inputs) {
            val expected = Utf8TextDecoder.firstMalformedOffset(data, 0, data.size)
            for (buffer in listOf(heap(data), native(data))) {
                for (cut in 0..data.size) {
                    assertEquals(expected, chunked(data, buffer, listOf(cut)), "${data.toList()} cut at $cut")
                }
            }
        }
    }

    @Test
    fun aMalformedSequenceThatBeganInAnEarlierChunkIsReportedBeforeTheChunk() {
        val data = bytes(0xE2, 0x82, 0x28)
        val buffer = heap(data)
        val first = Utf8Window.validate(buffer, 0, 2)
        assertIs<Utf8Progress.Valid>(first)
        assertEquals(2, first.pendingBytes)
        val second = Utf8Window.validate(buffer, 2, 1, first)
        assertIs<Utf8Progress.Malformed>(second)
        assertEquals(-2, second.at)
    }

    @Test
    fun aCutOffSequenceIsPendingNotMalformedUntilTheStreamEnds() {
        val data = bytes(0x61, 0xF0, 0x9F)
        val result = Utf8Window.validate(heap(data), 0, data.size)
        assertIs<Utf8Progress.Valid>(result)
        assertEquals(2, result.pendingBytes)
        assertTrue(!result.isBoundary)
        assertEquals(1, Utf8Window.firstMalformedOffset(heap(data), 0, data.size))
    }

    @Test
    fun longMixedTextValidates() {
        val sb = StringBuilder()
        repeat(2000) { sb.append("{\"name\":\"传感器/七号楼\",\"id\":").append(it).append(",\"é\":\"😀\"},") }
        val data = sb.toString().encodeToByteArray()
        checkAgainstReference(data)
        val bad = data.copyOf().also { it[data.size - 3] = 0xFF.toByte() }
        checkAgainstReference(bad)
    }
}
