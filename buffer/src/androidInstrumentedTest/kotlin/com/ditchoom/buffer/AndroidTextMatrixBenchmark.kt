package com.ditchoom.buffer

import androidx.benchmark.BlackHole
import androidx.benchmark.ExperimentalBlackHoleApi
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * The Android twin of the JVM `Utf8TextMatrixBenchmark`: UTF-8 encode, decode and size over content kind,
 * length, buffer kind and charAt-profile state, through androidx benchmark on a device.
 *
 * ART has no C2 and its `String.charAt` profile is not shared the way HotSpot's is, so `polluted` is the same
 * pollution routine as on the JVM and `fresh` the same process without it. Both are kept so the device is
 * judged on the same cells; a gap between them on a device would itself be the finding.
 *
 * Narrow a run with instrumentation arguments, each a comma list (absent = all):
 * `-Pandroid.testInstrumentationRunnerArguments.content=ascii,lone` (also `chars`, `buffer`, `profile`, `op`).
 * Whole matrix: `./gradlew :buffer:connectedBenchmarkAndroidTest
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.ditchoom.buffer.AndroidTextMatrixBenchmark`
 */
@OptIn(ExperimentalBlackHoleApi::class)
@RunWith(Parameterized::class)
@LargeTest
class AndroidTextMatrixBenchmark(
    private val content: String,
    private val chars: Int,
    private val buffer: String,
    private val profile: String,
    private val op: String,
) {
    @get:Rule
    val benchmarkRule = BenchmarkRule()

    @Test
    fun run() {
        if (profile == "polluted") pollute()
        val text = textOf(content, chars)
        val factory = if (buffer == "heap") BufferFactory.managed() else BufferFactory.Default
        val target = factory.allocate(MAX_BYTES_PER_CHAR * chars + Long.SIZE_BYTES)
        val encoded = factory.allocate(MAX_BYTES_PER_CHAR * chars + Long.SIZE_BYTES)
        encoded.writeText(text, Utf8.Lenient)
        val byteCount = encoded.position()
        when (op) {
            "encode" ->
                benchmarkRule.measureRepeated {
                    target.position(0)
                    target.writeText(text, Utf8.Lenient)
                    BlackHole.consume(target.position())
                }
            "decode" ->
                benchmarkRule.measureRepeated {
                    encoded.resetForRead()
                    BlackHole.consume(encoded.readText(byteCount, Utf8.Lenient))
                }
            "size" -> benchmarkRule.measureRepeated { BlackHole.consume(text.utf8Size()) }
            else -> error("unknown op $op")
        }
    }

    private fun pollute() {
        val wide = "漢字かな"
        var sum = 0
        repeat(POLLUTE_CALLS) { sum += wide[it % wide.length].code }
        sink = sum
        sinkText = "%7.1f".format(FORMATTED)
    }

    companion object {
        private const val MAX_BYTES_PER_CHAR = 4
        private const val POLLUTE_CALLS = 50
        private const val FORMATTED = 3.5
        private const val LONE_HIGH = 0xD83D
        private const val MIXED = "éあ😀"
        private var sink = 0
        private var sinkText = ""

        // ASCII, Latin-1, BMP (cjk), supplementary (emoji), mixed, surrogate edge (lone), as the JVM matrix names them.
        private val contents = listOf("ascii", "latin1", "cjk", "emoji", "mixedMiddle", "lone")
        private val lengths = listOf("8", "64", "1024", "65536")
        private val buffers = listOf("heap", "native")
        private val profiles = listOf("fresh", "polluted")
        private val ops = listOf("encode", "decode", "size")

        @JvmStatic
        @Parameterized.Parameters(name = "{4}-{0}-{1}-{2}-{3}")
        fun cells(): List<Array<Any>> {
            val args = InstrumentationRegistry.getArguments()

            fun pick(
                key: String,
                all: List<String>,
            ) = args.getString(key)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.also { chosen ->
                require(all.containsAll(chosen)) { "$key=$chosen is not within $all" }
            } ?: all
            return buildList {
                for (c in pick("content", contents)) {
                    for (n in pick("chars", lengths)) {
                        for (b in pick("buffer", buffers)) {
                            for (p in pick("profile", profiles)) {
                                for (o in pick("op", ops)) add(arrayOf<Any>(c, n.toInt(), b, p, o))
                            }
                        }
                    }
                }
            }
        }

        // The same texts as the JVM matrix and its correctness twin: exact [length] chars, no pair cut by the end.
        private fun textOf(
            content: String,
            length: Int,
        ): String {
            val chars = CharArray(length) { 'a' + (it % 26) }

            fun fill(unit: String) {
                for (i in chars.indices) chars[i] = unit[i % unit.length]
            }

            fun place(
                segment: String,
                at: Int,
            ) {
                for (k in segment.indices) if (at + k < length) chars[at + k] = segment[k]
            }
            when (content) {
                "latin1" -> fill("ÄÖüßéñ")
                "cjk" -> fill("漢字かな")
                "emoji" -> fill("😀🚀")
                "mixedMiddle" -> place(MIXED, length / 2)
                "lone" -> if (length > 0) chars[length / 2] = Char(LONE_HIGH)
            }
            if (length > 0 && content != "lone" && chars[length - 1].isHighSurrogate()) chars[length - 1] = 'x'
            return chars.concatToString()
        }
    }
}
