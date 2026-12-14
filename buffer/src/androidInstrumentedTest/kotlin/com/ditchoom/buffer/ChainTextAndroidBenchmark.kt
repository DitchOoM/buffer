package com.ditchoom.buffer

import android.util.Log
import androidx.benchmark.BlackHole
import androidx.benchmark.ExperimentalBlackHoleApi
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.filters.LargeTest
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.NativeLinkWrites
import com.ditchoom.buffer.pool.byteSegmentsOf
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * UTF-8 text on ART: the chain's encoder and the contiguous writeText, and the two ways of reading
 * the chars (charAt per char vs a getChars window) on their own, for ascii/latin2/cjk3/emoji4.
 */
@OptIn(ExperimentalBlackHoleApi::class, InternalBufferApi::class)
@RunWith(Parameterized::class)
@LargeTest
class ChainTextAndroidBenchmark(
    private val kind: String,
    private val chars: Int,
) {
    @get:Rule
    val benchmarkRule = BenchmarkRule()

    private val text =
        when (kind) {
            "ascii" -> "The quick brown fox jumps over the lazy dog 0123456789. "
            "latin2" -> "Größenänderung prüfen ÄÖÜß éèêë ñ "
            "cjk3" -> "漢字かな交じり文の符号化試験。"
            else -> "😀🚀🎉👍🔥"
        }.let { unit ->
            buildString { while (length < chars) append(unit) }.substring(0, chars).let {
                if (it.last().isHighSurrogate()) it.dropLast(1) + "x" else it
            }
        }

    @Test
    fun chain() = chainInto(BufferFactory.Default)

    @Test
    fun chainAddress() = chainInto(BufferFactory.Default, NativeLinkWrites.Address)

    @Test
    fun chainIndexed() = chainInto(BufferFactory.Default, NativeLinkWrites.Indexed)

    @Test
    fun chainStaged() = chainInto(BufferFactory.Default, NativeLinkWrites.Staged)

    // Heap links: the chain writes the backing array, not native memory through Unsafe.putByte.
    @Test
    fun chainHeap() = chainInto(BufferFactory.managed())

    private fun chainInto(
        factory: BufferFactory,
        writes: NativeLinkWrites? = null,
    ) {
        val pool = BufferPool(maxPoolSize = 512, defaultBufferSize = 16384.bytes, factory = factory)
        val chain = ChainedWriteBuffer(pool)
        if (writes != null) chain.nativeWrites = writes
        benchmarkRule.measureRepeated {
            val slot = chain.reserve(4)
            chain.writeText(text)
            val length = chain.bytesAfter(slot)
            chain.settle(slot, 4) { it.writeInt(length) }
            val segments = byteSegmentsOf(chain.sealHandle())
            var sum = 0
            segments.forEachRun { sum += it.remaining() }
            segments.close()
            BlackHole.consume(sum)
        }
        chain.release()
    }

    @Test
    fun contiguous() {
        val target = BufferFactory.Default.allocate((3 * chars + 8).bytes)
        benchmarkRule.measureRepeated {
            target.resetForWrite()
            target.writeText(text)
            BlackHole.consume(target.position())
        }
    }

    @Test
    fun readCharAt() {
        val out = ByteArray(4 * chars)
        benchmarkRule.measureRepeated { BlackHole.consume(encode(out, chars) { text[it].code }) }
    }

    @Test
    fun readWindow() {
        val out = ByteArray(4 * chars)
        val window = CharArray(WINDOW)
        benchmarkRule.measureRepeated {
            var pos = 0
            var from = 0
            while (from < chars) {
                var count = minOf(WINDOW, chars - from)
                if (from + count < chars && text[from + count - 1].isHighSurrogate()) count--
                text.toCharArray(window, 0, from, from + count)
                pos += encode(out, count, pos) { window[it].code }
                from += count
            }
            BlackHole.consume(pos)
        }
    }

    // Whether ART keeps this text compressed (8-bit): String.count's low bit is the flag (0 = compressed).
    @Test
    fun compression() {
        val flag =
            runCatching {
                val f = String::class.java.getDeclaredField("count").apply { isAccessible = true }
                if (f.getInt(text) and 1 == 0) "compressed" else "uncompressed"
            }.getOrElse { "unknown(${it.javaClass.simpleName})" }
        Log.i("ChainTextBench", "compression kind=$kind chars=$chars $flag")
    }

    private inline fun encode(
        out: ByteArray,
        count: Int,
        start: Int = 0,
        charAt: (Int) -> Int,
    ): Int {
        var p = start
        var i = 0
        while (i < count) {
            val c = charAt(i)
            if (c < 0x80) {
                out[p++] = c.toByte()
            } else if (c < 0x800) {
                out[p++] = (0xC0 or (c shr 6)).toByte()
                out[p++] = (0x80 or (c and 0x3F)).toByte()
            } else if (c in 0xD800..0xDBFF && i + 1 < count) {
                val cp = 0x10000 + ((c - 0xD800) shl 10) + (charAt(i + 1) - 0xDC00)
                out[p++] = (0xF0 or (cp shr 18)).toByte()
                out[p++] = (0x80 or ((cp shr 12) and 0x3F)).toByte()
                out[p++] = (0x80 or ((cp shr 6) and 0x3F)).toByte()
                out[p++] = (0x80 or (cp and 0x3F)).toByte()
                i++
            } else {
                out[p++] = (0xE0 or (c shr 12)).toByte()
                out[p++] = (0x80 or ((c shr 6) and 0x3F)).toByte()
                out[p++] = (0x80 or (c and 0x3F)).toByte()
            }
            i++
        }
        return p - start
    }

    companion object {
        private const val WINDOW = 512

        @JvmStatic
        @Parameterized.Parameters(name = "{0}_{1}")
        fun params(): List<Array<Any>> =
            listOf("ascii", "latin2", "cjk3", "emoji4").flatMap { kind ->
                listOf(1024, 1048576).map { arrayOf<Any>(kind, it) }
            }
    }
}
