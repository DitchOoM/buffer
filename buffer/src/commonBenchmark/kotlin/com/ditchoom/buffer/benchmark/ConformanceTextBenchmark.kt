package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.StreamingStringDecoder
import com.ditchoom.buffer.Utf8
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.Warmup

/**
 * Text decode/encode matrix measured with the JVM String.charAt profile POLLUTED: [pollute] runs a UTF-16 String
 * charAt loop before anything else, as every real application has (a lone Latin-1 profile flatters text loops).
 * Rows: readText Lenient and Strict, ISO-8859-1 / ASCII readString, streaming decode, writeText, each over
 * ASCII-only / mixed 2-3-byte / CJK / emoji at 16, 1024 and 65536 chars.
 *
 *   ./gradlew :buffer:jvmBenchmark -PbenchmarkConfig=conformance
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
open class ConformanceTextBenchmark {
    private lateinit var sources: Array<Source>
    private lateinit var latin1: Array<Source>
    private lateinit var texts: Array<String>
    private lateinit var sink: PlatformBuffer
    private lateinit var decoder: StreamingStringDecoder
    private val out = StringBuilder(SIZES[2] + 8)

    @Setup
    fun setup() {
        sink0 = pollute()
        val kinds = arrayOf(ASCII, MIXED, CJK, EMOJI)
        texts = Array(kinds.size * SIZES.size) { build(kinds[it / SIZES.size], SIZES[it % SIZES.size]) }
        sources = Array(texts.size) { source(texts[it], Charset.UTF8) }
        latin1 = Array(SIZES.size) { source(build(ASCII, SIZES[it]), Charset.UTF8) }
        sink = BufferFactory.Default.allocate(SIZES[2] * 4 + 16)
        decoder = StreamingStringDecoder()
    }

    private fun read(
        i: Int,
        strict: Boolean,
    ): String {
        val s = sources[i]
        s.buffer.position(0)
        return s.buffer.readText(s.length, if (strict) Utf8.Strict else Utf8.Lenient)
    }

    private fun stream(i: Int): Int {
        val s = sources[i]
        s.buffer.position(0)
        out.clear()
        decoder.reset()
        val n = decoder.decode(s.buffer, out)
        return n + decoder.finish(out)
    }

    private fun write(i: Int): Int {
        sink.resetForWrite()
        sink.writeText(texts[i], Utf8.Lenient)
        return sink.position()
    }

    private fun rs(
        a: Array<Source>,
        i: Int,
        cs: Charset,
    ): String {
        val s = a[i]
        s.buffer.position(0)
        return s.buffer.readString(s.length, cs)
    }

    // index = kind * 3 + size (0=16, 1=1K, 2=64K)
    @Benchmark fun lenAscii16(): String = read(0, false)

    @Benchmark fun lenAscii1k(): String = read(1, false)

    @Benchmark fun lenAscii64k(): String = read(2, false)

    @Benchmark fun lenMixed16(): String = read(3, false)

    @Benchmark fun lenMixed1k(): String = read(4, false)

    @Benchmark fun lenMixed64k(): String = read(5, false)

    @Benchmark fun lenCjk16(): String = read(6, false)

    @Benchmark fun lenCjk1k(): String = read(7, false)

    @Benchmark fun lenCjk64k(): String = read(8, false)

    @Benchmark fun lenEmoji16(): String = read(9, false)

    @Benchmark fun lenEmoji1k(): String = read(10, false)

    @Benchmark fun lenEmoji64k(): String = read(11, false)

    @Benchmark fun strAscii16(): String = read(0, true)

    @Benchmark fun strAscii1k(): String = read(1, true)

    @Benchmark fun strAscii64k(): String = read(2, true)

    @Benchmark fun strMixed16(): String = read(3, true)

    @Benchmark fun strMixed1k(): String = read(4, true)

    @Benchmark fun strMixed64k(): String = read(5, true)

    @Benchmark fun strCjk1k(): String = read(7, true)

    @Benchmark fun strCjk64k(): String = read(8, true)

    @Benchmark fun strEmoji1k(): String = read(10, true)

    @Benchmark fun streamAscii16(): Int = stream(0)

    @Benchmark fun streamAscii1k(): Int = stream(1)

    @Benchmark fun streamAscii64k(): Int = stream(2)

    @Benchmark fun streamMixed16(): Int = stream(3)

    @Benchmark fun streamMixed1k(): Int = stream(4)

    @Benchmark fun streamMixed64k(): Int = stream(5)

    @Benchmark fun streamCjk64k(): Int = stream(8)

    @Benchmark fun streamEmoji64k(): Int = stream(11)

    @Benchmark fun latin1Read16(): String = rs(latin1, 0, Charset.ISOLatin1)

    @Benchmark fun latin1Read1k(): String = rs(latin1, 1, Charset.ISOLatin1)

    @Benchmark fun latin1Read64k(): String = rs(latin1, 2, Charset.ISOLatin1)

    @Benchmark fun asciiRead1k(): String = rs(latin1, 1, Charset.ASCII)

    @Benchmark fun asciiRead64k(): String = rs(latin1, 2, Charset.ASCII)

    @Benchmark fun encAscii16(): Int = write(0)

    @Benchmark fun encAscii1k(): Int = write(1)

    @Benchmark fun encAscii64k(): Int = write(2)

    @Benchmark fun encMixed16(): Int = write(3)

    @Benchmark fun encMixed1k(): Int = write(4)

    @Benchmark fun encMixed64k(): Int = write(5)

    @Benchmark fun encCjk64k(): Int = write(8)

    @Benchmark fun encEmoji64k(): Int = write(11)

    private class Source(
        val buffer: PlatformBuffer,
        val length: Int,
    )

    companion object {
        private val SIZES = intArrayOf(16, 1024, 64 * 1024)
        private const val ASCII = 0
        private const val MIXED = 1
        private const val CJK = 2
        private const val EMOJI = 3

        @Suppress("unused")
        var sink0: Int = 0

        /** A UTF-16 String charAt loop: gives the JVM-wide charAt branch profile its UTF-16 side. */
        private fun pollute(): Int {
            val s = "polluted€世界 text with a UTF-16 coder".repeat(64)
            var h = 0
            for (round in 0 until 400) {
                for (i in 0 until s.length) h += s[i].code
            }
            return h
        }

        private fun build(
            kind: Int,
            chars: Int,
        ): String {
            val sb = StringBuilder(chars + 4)
            when (kind) {
                ASCII -> for (i in 0 until chars) sb.append((32 + i % 95).toChar())
                MIXED -> {
                    val p = "Hello woré The quick世brown foxüjumps ove界 "
                    while (sb.length < chars) sb.append(p)
                }
                CJK -> {
                    val p = "é世ü界"
                    while (sb.length < chars) sb.append(p)
                }
                else -> while (sb.length + 2 <= chars) sb.append('\uD83D').append('\uDE00')
            }
            return sb.substring(0, chars.coerceAtMost(sb.length)).let {
                if (it.isNotEmpty() && it.last().isHighSurrogate()) it.dropLast(1) else it
            }
        }

        private fun source(
            text: String,
            charset: Charset,
        ): Source {
            val b = BufferFactory.Default.allocate(text.length * 4 + 8)
            b.writeString(text, charset)
            val n = b.position()
            b.resetForRead()
            return Source(b, n)
        }
    }
}
