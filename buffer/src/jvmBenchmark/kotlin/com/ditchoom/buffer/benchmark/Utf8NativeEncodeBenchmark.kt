package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.writeString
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
 * UTF-8 encode of one string into a native buffer already big enough (encodeUtf8ToNative and its
 * substituting twin): ASCII, Latin-1 (2-byte), CJK (3-byte) and emoji (surrogate pairs).
 *
 * `profile = mixed` first encodes ASCII text, as a process that writes both kinds does, so C2
 * compiles the encoder with `String.charAt`'s UTF-16 branch unseen; `pure` sees one kind only.
 */
@State(Scope.Thread)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 4, time = 1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
open class Utf8NativeEncodeBenchmark {
    @Param("ascii", "latin2", "cjk3", "emoji4")
    var kind = ""

    @Param("64", "1024", "1048576")
    var chars = 0

    @Param("pure", "mixed")
    var profile = ""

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
        target = BufferFactory.Default.allocate((MAX_UTF8_BYTES_PER_CHAR * chars + Long.SIZE_BYTES).bytes)
        if (profile == "mixed") {
            val ascii = "The quick brown fox jumps over the lazy dog 0123456789. ".repeat(WARM_REPEAT)
            val warm = BufferFactory.Default.allocate(ascii.length.bytes)
            repeat(WARM_ROUNDS) {
                warm.position(0)
                warm.writeText(ascii, Utf8.Lenient)
                warm.position(0)
                warm.writeString(ascii)
            }
        }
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
        target.writeString(text)
        return target.position()
    }
}

private const val MAX_UTF8_BYTES_PER_CHAR = 3
private const val WARM_REPEAT = 20
private const val WARM_ROUNDS = 50_000
