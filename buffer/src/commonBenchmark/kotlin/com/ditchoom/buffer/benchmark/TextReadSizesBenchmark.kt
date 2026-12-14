package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.StreamingStringDecoder
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.readString
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeString
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State

/**
 * UTF-8 decode at the sizes a protocol header, a frame and a page are, for ASCII and for non-ASCII text:
 * `readText(Lenient)`, `readString(UTF8)` and the streaming decoder over one buffer.
 *
 *   ./gradlew :buffer:macosArm64BenchmarkTextSizesBenchmark
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
open class TextReadSizesBenchmark {
    @Param("16", "256", "4096", "65536")
    var size: Int = 16

    @Param("ascii", "mixed")
    var kind: String = "ascii"

    private lateinit var source: PlatformBuffer
    private var length = 0
    private lateinit var decoder: StreamingStringDecoder
    private val out = StringBuilder()

    @Setup
    fun setup() {
        val text =
            if (kind == "ascii") {
                CharArray(size) { (32 + it % 95).toChar() }.concatToString()
            } else {
                val sb = StringBuilder()
                // 2, 3, 2 and 3 byte characters: 10 bytes per 4 chars, trimmed to the budget
                val pattern = "é世ü界"
                var used = 0
                var i = 0
                while (true) {
                    val c = pattern[i++ % 4]
                    val n = if (c.code < 0x800) 2 else 3
                    if (used + n > size) break
                    sb.append(c)
                    used += n
                }
                sb.toString()
            }
        source = BufferFactory.Default.allocate((size + 8).bytes)
        source.writeString(text)
        length = source.position()
        source.resetForRead()
        decoder = StreamingStringDecoder()
    }

    @Benchmark
    fun readTextLenient(): String {
        source.position(0)
        return source.readText(length, Utf8.Lenient)
    }

    @Benchmark
    fun readStringUtf8(): String {
        source.position(0)
        return source.readString(length)
    }

    @Benchmark
    fun streamDecode(): Int {
        source.position(0)
        out.clear()
        decoder.reset()
        return decoder.decode(source, out) + decoder.finish(out)
    }
}
