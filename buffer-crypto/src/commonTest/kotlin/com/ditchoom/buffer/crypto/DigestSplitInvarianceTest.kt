package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.toHexString
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A message gives one digest however it is cut into updates: every length around a block (the block is filled in runs, so the
 * cut points that matter are 0, 1, block - 1, block, block + 1), and a known answer that spans two blocks.
 */
class DigestSplitInvarianceTest {
    private class Algorithm(
        val name: String,
        val digestBytes: Int,
        val digest: (List<ReadBuffer>, WriteBuffer) -> Unit,
    )

    private val algorithms =
        listOf(
            Algorithm("sha256", 32) { parts, out -> Sha256Digest().also { d -> parts.forEach { d.update(it) } }.digestInto(out) },
            Algorithm("sha384", 48) { parts, out -> Sha384Digest().also { d -> parts.forEach { d.update(it) } }.digestInto(out) },
            Algorithm("sha512", 64) { parts, out -> Sha512Digest().also { d -> parts.forEach { d.update(it) } }.digestInto(out) },
        )

    private fun message(size: Int): PlatformBuffer {
        val b = BufferFactory.managed().allocate(size.bytes)
        for (i in 0 until size) b.writeByte((i * 31 + 7).toByte())
        b.resetForRead()
        return b
    }

    private fun parts(
        whole: PlatformBuffer,
        cuts: List<Int>,
    ): List<ReadBuffer> {
        val size = whole.remaining()
        val points = (listOf(0) + cuts.filter { it in 1 until size } + size).distinct().sorted()
        return points.zipWithNext { from, to -> whole.slice(from, to - from) }
    }

    private fun hex(
        algorithm: Algorithm,
        parts: List<ReadBuffer>,
    ): String {
        val out = BufferFactory.Default.allocate(algorithm.digestBytes.bytes)
        algorithm.digest(parts, out)
        out.resetForRead()
        return out.toHexString(0, algorithm.digestBytes)
    }

    @Test
    fun everyCutOfAMessageGivesTheSameDigest() {
        for (algorithm in algorithms) {
            val block = if (algorithm.digestBytes == 32) 64 else 128
            for (size in listOf(0, 1, 55, 56, 63, 64, 65, 111, 112, 127, 128, 129, 255, 256, 257, 300)) {
                val whole = message(size)
                val expected = hex(algorithm, listOf(message(size)))
                for (cut in listOf(1, 7, block - 1, block, block + 1, 2 * block - 1)) {
                    val cuts = listOf(cut, size - cut, cut * 2)
                    assertEquals(expected, hex(algorithm, parts(whole, cuts)), "${algorithm.name} size=$size cut=$cut")
                }
                val bytewise = (1 until size).toList()
                assertEquals(expected, hex(algorithm, parts(whole, bytewise)), "${algorithm.name} size=$size one byte at a time")
            }
        }
    }

    @Test
    fun aKnownAnswerAcrossTwoBlocks() {
        val text = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
        val input = BufferFactory.managed().allocate(text.length.bytes)
        for (c in text) input.writeByte(c.code.toByte())
        input.resetForRead()
        val out = BufferFactory.Default.allocate(32.bytes)
        algorithms[0].digest(listOf(input.slice(0, 20), input.slice(20, text.length - 20)), out)
        out.resetForRead()
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1", out.toHexString(0, 32))
    }
}
