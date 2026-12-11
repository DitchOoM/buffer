package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.writeText
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.Warmup

/**
 * UTF-8 encode of one string into a heap (array-backed) buffer already big enough: ASCII,
 * Latin-1 (2-byte), CJK (3-byte) and emoji (surrogate pairs), under Strict and Lenient.
 */
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 4, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
open class Utf8HeapEncodeBenchmark {
    @Param("ascii", "latin2", "cjk3", "emoji4")
    var kind = ""

    @Param("16", "64", "1024", "65536")
    var chars = 0

    private lateinit var text: String
    private lateinit var target: PlatformBuffer

    @Setup
    fun setup() {
        val unit =
            when (kind) {
                "ascii" -> "The quick brown fox jumps over the lazy dog 0123456789. "
                "latin2" -> "Größenänderung prüfen ÄÖÜß éèêë ñ "
                "cjk3" -> "漢字かな交じり文の符号化試験。"
                else -> "😀🚀🎉👍🔥"
            }
        text =
            buildString { while (length < chars) append(unit) }.substring(0, chars).let {
                if (it.last().isHighSurrogate()) it.dropLast(1) + "x" else it
            }
        target = BufferFactory.managed().allocate((HEAP_MAX_UTF8_BYTES_PER_CHAR * chars + Long.SIZE_BYTES).bytes)
    }

    @Benchmark
    fun lenient(): Int {
        target.position(0)
        target.writeText(text, Utf8.Lenient)
        return target.position()
    }

    @Benchmark
    fun strict(): Int {
        target.position(0)
        target.writeText(text, Utf8.Strict)
        return target.position()
    }
}

private const val HEAP_MAX_UTF8_BYTES_PER_CHAR = 3
