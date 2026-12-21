@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The proof decodes exactly what the lenient decode does for valid UTF-8, and only the validator makes one. */
class Utf8CheckedTests {
    private val factories: List<Pair<String, BufferFactory>> =
        listOf(
            "default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun randomText(
        random: Random,
        codePoints: Int,
    ): String {
        val sb = StringBuilder()
        repeat(codePoints) {
            val cp =
                when (random.nextInt(6)) {
                    0 -> random.nextInt(0x00, 0x80)
                    1 -> random.nextInt(0x80, 0x800)
                    2 -> random.nextInt(0x800, 0xD800)
                    3 -> random.nextInt(0xE000, 0x10000)
                    4 -> random.nextInt(0x10000, 0x110000)
                    else -> intArrayOf(0x7F, 0x80, 0x7FF, 0x800, 0xD7FF, 0xE000, 0xFFFF, 0x10000, 0x10FFFF)[random.nextInt(9)]
                }
            if (cp < 0x10000) {
                sb.append(cp.toChar())
            } else {
                val v = cp - 0x10000
                sb.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
            }
        }
        return sb.toString()
    }

    private fun bufferOf(
        factory: BufferFactory,
        bytes: ByteArray,
        pad: Int,
    ): PlatformBuffer {
        val b = factory.allocate((bytes.size + pad + 8).bytes)
        repeat(pad) { b.writeByte(0x7A) }
        b.writeBytes(bytes)
        b.resetForRead()
        b.position(pad)
        b.setLimit(pad + bytes.size)
        return b
    }

    @Test
    fun checkedDecodeMatchesLenientForRandomValidUtf8() {
        val random = Random(20261221)
        repeat(300) { round ->
            val text = randomText(random, random.nextInt(0, 400))
            val bytes = text.encodeToByteArray()
            for ((name, factory) in factories) {
                val pad = random.nextInt(0, 5)
                val expected = bufferOf(factory, bytes, pad).readText(bytes.size, Utf8.Lenient)
                assertEquals(text, expected, "reference $name round $round")
                val buffer = bufferOf(factory, bytes, pad)
                val proof = validProof(Utf8Checked.of(buffer, pad, bytes.size))
                assertEquals(bytes.size, proof.byteCount)
                assertEquals(text, buffer.readText(proof), "$name round $round")
                assertEquals(pad + bytes.size, buffer.position(), "$name consumed")
            }
        }
    }

    @Test
    fun fourByteSequencesAndBoundaries() {
        val texts =
            listOf(
                "",
                "a",
                "\u007F",
                "\u0080",
                "\u07FF",
                "\u0800",
                "\uD7FF",
                "\uE000",
                "\uFFFF",
                "\uD800\uDC00",
                "\uDBFF\uDFFF",
                "😀😀😀",
                "a😀b",
            )
        for (text in texts) {
            val bytes = text.encodeToByteArray()
            for ((name, factory) in factories) {
                val buffer = bufferOf(factory, bytes, 0)
                val proof = validProof(Utf8Checked.of(buffer, 0, bytes.size))
                assertEquals(text, buffer.readText(proof), name)
            }
        }
    }

    @Test
    fun checkerCarriesACharacterAcrossPiecesAndProvesTheWhole() {
        val text = "ab日本語😀cd"
        val bytes = text.encodeToByteArray()
        for (cut in 0..bytes.size) {
            val buffer = bufferOf(BufferFactory.managed(), bytes, 0)
            val checker = Utf8Checker()
            assertTrue(checker.check(buffer, 0, cut))
            assertTrue(checker.check(buffer, cut, bytes.size - cut))
            assertTrue(checker.atBoundary)
            assertEquals(bytes.size.toLong(), checker.checkedBytes)
            assertEquals(text, buffer.readText(validProof(checker.proof())), "cut $cut")
        }
    }

    @Test
    fun noProofForUncheckedBytes() {
        val bad =
            listOf(
                byteArrayOf(0xC0.toByte(), 0x80.toByte()), // overlong
                byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()), // encoded surrogate
                byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()), // past U+10FFFF
                byteArrayOf(0x80.toByte()), // bare continuation
                byteArrayOf(0xE6.toByte(), 0x97.toByte()), // cut off
            )
        for (bytes in bad) {
            val buffer = bufferOf(BufferFactory.managed(), bytes, 0)
            assertTrue(Utf8Checked.of(buffer, 0, bytes.size) !is Utf8Check.Valid)
        }
        val checker = Utf8Checker()
        val cutOff = bufferOf(BufferFactory.managed(), bad.last(), 0)
        assertTrue(checker.check(cutOff, 0, 2))
        val open = checker.proof()
        assertTrue(open is Utf8Check.Incomplete)
        assertEquals(0, open.at)
        val malformed = bufferOf(BufferFactory.managed(), bad.first(), 0)
        val fresh = Utf8Checker()
        assertTrue(!fresh.check(malformed, 0, 2))
        assertEquals(0, fresh.malformedAt)
        assertEquals(0L, fresh.checkedBytes)
    }

    @Test
    fun decodeNeedsTheBytesTheProofCounts() {
        val bytes = "hello".encodeToByteArray()
        val buffer = bufferOf(BufferFactory.managed(), bytes, 0)
        val proof = validProof(Utf8Checked.of(buffer, 0, bytes.size))
        buffer.setLimit(3)
        assertFailsWith<BufferUnderflowException> { buffer.readText(proof) }
        assertEquals(0, buffer.position())
    }

    @Test
    fun resultsNameWhyThereIsNoProof() {
        val malformed = bufferOf(BufferFactory.managed(), byteArrayOf(0x61, 0xC0.toByte(), 0x80.toByte()), 0)
        assertEquals(1, assertIs<Utf8Check.Malformed>(Utf8Checked.of(malformed, 0, 3)).at)
        val cut = bufferOf(BufferFactory.managed(), byteArrayOf(0x61, 0xE6.toByte(), 0x97.toByte()), 0)
        assertEquals(1, assertIs<Utf8Check.Incomplete>(Utf8Checked.of(cut, 0, 3)).at)
        assertEquals(0, Utf8Checked.Empty.byteCount)
        assertEquals("", bufferOf(BufferFactory.managed(), ByteArray(0), 0).readText(Utf8Checked.Empty))
    }

    @Test
    fun proveHandsOutTheProofWithoutAResultObject() {
        val bytes = "a日".encodeToByteArray()
        val buffer = bufferOf(BufferFactory.managed(), bytes, 0)
        val checker = Utf8Checker()
        assertTrue(checker.check(buffer, 0, bytes.size))
        val n = checker.prove(onValid = { it.byteCount }, onIncomplete = { -1 })
        assertEquals(bytes.size, n)
    }

    private fun validProof(check: Utf8Check): Utf8Checked = assertIs<Utf8Check.Valid>(check).proof
}
