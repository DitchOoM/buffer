// UTF-8 byte patterns are the subject under test; naming each literal would obscure the cases.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/**
 * The [ReadBuffer.readText] decode at every size a fast path could special-case (word-sized ASCII
 * scans, scratch growth, chunk edges), at every offset a multi-byte scalar can straddle the read
 * limit, and on ill-formed input placed where a scan would see it inside a word or in the tail.
 * Every expectation comes from the reference decoder, so a platform shortcut that disagrees with
 * the contract anywhere fails here.
 */
class ReadTextBoundaryTests {
    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private val factories =
        listOf(
            "default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    /** [block] sees [data] at position 0 of a plain buffer, then of a slice whose memory starts 3 bytes in. */
    private fun forEachBuffer(
        data: ByteArray,
        block: (name: String, buffer: ReadBuffer) -> Unit,
    ) {
        for ((name, factory) in factories) {
            factory.allocate((data.size + 8).bytes).use { buffer ->
                buffer.writeBytes(data)
                buffer.resetForRead()
                block(name, buffer)
            }
            factory.allocate((data.size + 11).bytes).use { buffer ->
                buffer.writeBytes(bytes(0x7F, 0xFF, 0x80))
                buffer.writeBytes(data)
                buffer.resetForRead()
                buffer.position(3)
                block("$name/slice", buffer.slice())
            }
        }
    }

    private fun assertDecodesLikeReference(
        data: ByteArray,
        label: String,
    ) {
        val offset = Utf8TextDecoder.firstMalformedOffset(data, 0, data.size)
        val substituted = Utf8TextDecoder.decodeSubstituting(data, 0, data.size)
        forEachBuffer(data) { name, buffer ->
            if (offset == Utf8TextDecoder.WELL_FORMED) {
                assertEquals(substituted, buffer.readText(data.size, Utf8.Strict), "strict [$label/$name]")
                assertEquals(data.size, buffer.position(), "strict consumes [$label/$name]")
                buffer.position(0)
                val checked = buffer.readText(data.size, Utf8.Checked)
                assertIs<DecodedText.Text>(checked, "checked [$label/$name]")
                assertEquals(substituted, checked.value, "checked [$label/$name]")
            } else {
                val e =
                    assertFailsWith<MalformedTextException.IllFormedBytes>("strict [$label/$name]") {
                        buffer.readText(data.size, Utf8.Strict)
                    }
                assertEquals(offset, e.byteOffset, "strict offset [$label/$name]")
                assertEquals(0, buffer.position(), "strict rejection is atomic [$label/$name]")
                val checked = buffer.readText(data.size, Utf8.Checked)
                assertIs<DecodedText.Malformed>(checked, "checked [$label/$name]")
                assertEquals(offset, checked.byteOffset, "checked offset [$label/$name]")
                assertEquals(0, buffer.position(), "checked rejection is atomic [$label/$name]")
            }
            buffer.position(0)
            assertEquals(substituted, buffer.readText(data.size, Utf8.Lenient), "lenient [$label/$name]")
            assertEquals(data.size, buffer.position(), "lenient consumes [$label/$name]")
        }
    }

    private val scripts =
        listOf(
            "ascii" to "sensors/building-7/floor-3/room-12/temperature ",
            "latin1" to "Größe café façade naïve résumé ",
            "latin2" to "Zażółć gęślą jaźń Łódź ",
            "cjk3" to "传感器/七号楼/三层/十二号房间/温度 ",
            "emoji4" to "😀🎉👍🚀",
        )

    /** The longest prefix of [unit] repeated whose UTF-8 form is at most [maxBytes] bytes. */
    private fun textOfAtMost(
        unit: String,
        maxBytes: Int,
    ): String {
        val sb = StringBuilder()
        var size = 0
        var i = 0
        while (true) {
            val cp = unit[i % unit.length]
            val isPair = cp.isHighSurrogate()
            val chunk = if (isPair) unit.substring(i % unit.length, i % unit.length + 2) else cp.toString()
            val n = chunk.utf8Size()
            if (size + n > maxBytes) return sb.toString()
            sb.append(chunk)
            size += n
            i += chunk.length
        }
    }

    @Test
    fun wellFormedTextDecodesAtEverySizeAFastPathCouldSpecialCase() {
        val sizes = listOf(0, 1, 7, 8, 9, 15, 16, 17, 46, 63, 64, 65, 255, 256, 257, 512, 4096, 16384, 65537, 200_000)
        for ((script, unit) in scripts) {
            for (size in sizes) {
                val text = textOfAtMost(unit, size)
                assertDecodesLikeReference(text.encodeToByteArray(), "$script/$size")
            }
        }
    }

    @Test
    fun aRealReplacementCharacterIsWellFormed() {
        // U+FFFD is EF BF BD: a valid scalar. A decoder that uses U+FFFD in its output as a
        // malformed signal must re-decode and still return it, under every policy.
        val longAscii = "x".repeat(40)
        val texts =
            listOf(
                "�",
                "a�b",
                "$longAscii�",
                "�$longAscii",
                "$longAscii�$longAscii�",
                "Größe�传感器😀",
                "�".repeat(1000),
            )
        for (text in texts) {
            val data = text.encodeToByteArray()
            assertEquals(Utf8TextDecoder.WELL_FORMED, Utf8TextDecoder.firstMalformedOffset(data, 0, data.size))
            assertDecodesLikeReference(data, "U+FFFD in ${text.length} chars")
        }
    }

    private val illFormed =
        listOf(
            "overlong C0" to bytes(0xC0, 0x80),
            "overlong C1" to bytes(0xC1, 0xBF),
            "overlong E0 80" to bytes(0xE0, 0x80, 0x80),
            "overlong E0 9F" to bytes(0xE0, 0x9F, 0xBF),
            "overlong F0 80" to bytes(0xF0, 0x80, 0x80, 0x80),
            "overlong F0 8F" to bytes(0xF0, 0x8F, 0xBF, 0xBF),
            "high surrogate D800" to bytes(0xED, 0xA0, 0x80),
            "high surrogate DBFF" to bytes(0xED, 0xAF, 0xBF),
            "low surrogate DC00" to bytes(0xED, 0xB0, 0x80),
            "low surrogate DFFF" to bytes(0xED, 0xBF, 0xBF),
            "surrogate pair as CESU-8" to bytes(0xED, 0xA0, 0xBD, 0xED, 0xB8, 0x80),
            "above U+10FFFF" to bytes(0xF4, 0x90, 0x80, 0x80),
            "F5 lead" to bytes(0xF5, 0x80, 0x80, 0x80),
            "FF" to bytes(0xFF),
            "lone continuation 80" to bytes(0x80),
            "lone continuation BF" to bytes(0xBF),
            "truncated 2 then ASCII" to bytes(0xC3, 0x41),
            "truncated 3 then ASCII" to bytes(0xE2, 0x82, 0x41),
            "truncated 4 then ASCII" to bytes(0xF0, 0x9F, 0x98, 0x41),
            "truncated 2 at end" to bytes(0xC3),
            "truncated 3 at end" to bytes(0xE2, 0x82),
            "truncated 4 at end" to bytes(0xF0, 0x9F, 0x98),
        )

    @Test
    fun illFormedInputMatchesTheReferenceWhereverItSits() {
        // ASCII prefixes of 0..17 put the bad bytes at every lane of an 8-byte word and in the
        // scalar tail of a word-at-a-time scan; the suffix variants put valid text after it.
        for ((label, bad) in illFormed) {
            assertNotEquals(
                Utf8TextDecoder.WELL_FORMED,
                Utf8TextDecoder.firstMalformedOffset(bad, 0, bad.size),
                "vector is ill-formed [$label]",
            )
            for (prefix in 0..17) {
                val head = "a".repeat(prefix).encodeToByteArray()
                assertDecodesLikeReference(head + bad, "$label after $prefix")
                val tail = "tail é€".encodeToByteArray()
                assertDecodesLikeReference(head + bad + tail, "$label after $prefix, then text")
            }
            assertDecodesLikeReference("传感器".encodeToByteArray() + bad, "$label after CJK")
        }
    }

    @Test
    fun aMultiByteScalarStraddlingTheReadLimitIsTruncatedNotReadPast() {
        // The buffer holds the WHOLE scalar; only the read length cuts it. A decoder that reads
        // past the window would see a valid continuation and wrongly succeed.
        for (scalar in listOf("é", "ł", "€", "传", "😀")) {
            val encoded = scalar.encodeToByteArray()
            for (prefix in 0..17) {
                val head = "a".repeat(prefix)
                val data = (head + scalar + "Z").encodeToByteArray()
                for (cut in 1 until encoded.size) {
                    val window = data.copyOf(prefix + cut)
                    val expectedLenient = Utf8TextDecoder.decodeSubstituting(window, 0, window.size)
                    forEachBuffer(data) { name, buffer ->
                        val label = "$scalar cut $cut after $prefix [$name]"
                        val e =
                            assertFailsWith<MalformedTextException.IllFormedBytes>(label) {
                                buffer.readText(prefix + cut, Utf8.Strict)
                            }
                        assertEquals(prefix, e.byteOffset, "offset is the lead byte $label")
                        assertEquals(0, buffer.position(), "atomic $label")
                        val checked = buffer.readText(prefix + cut, Utf8.Checked)
                        assertIs<DecodedText.Malformed>(checked, label)
                        assertEquals(prefix, checked.byteOffset, label)
                        assertEquals(expectedLenient, buffer.readText(prefix + cut, Utf8.Lenient), label)
                        assertEquals(prefix + cut, buffer.position(), "lenient stops at the limit $label")
                    }
                }
                forEachBuffer(data) { name, buffer ->
                    assertEquals(head + scalar, buffer.readText(prefix + encoded.size, Utf8.Strict), "whole [$name]")
                    assertEquals("Z", buffer.readText(1, Utf8.Strict), "next read starts after it [$name]")
                }
            }
        }
    }

    @Test
    fun consecutiveReadsShareNoState() {
        // Large then small, malformed then valid, multi-byte then ASCII: on the same thread, each
        // read's answer depends only on its own bytes.
        val big = textOfAtMost("传感器/七号楼 ", 70_000)
        val sequence =
            listOf(
                big.encodeToByteArray(),
                "abc".encodeToByteArray(),
                bytes(0x41, 0xE2, 0x82),
                "€uro".encodeToByteArray(),
                bytes(0xED, 0xA0, 0x80),
                "x".encodeToByteArray(),
                ByteArray(0),
                "Größe".encodeToByteArray(),
            )
        for ((name, factory) in factories) {
            val total = sequence.sumOf { it.size }
            factory.allocate(total.bytes).use { buffer ->
                for (chunk in sequence) buffer.writeBytes(chunk)
                buffer.resetForRead()
                for (chunk in sequence) {
                    val expected = Utf8TextDecoder.decodeSubstituting(chunk, 0, chunk.size)
                    assertEquals(expected, buffer.readText(chunk.size, Utf8.Lenient), "[$name] ${chunk.size} B")
                }
                assertEquals(total, buffer.position(), "[$name]")
            }
        }
    }
}
