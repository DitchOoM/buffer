package com.ditchoom.buffer

import androidx.benchmark.BlackHole
import androidx.benchmark.ExperimentalBlackHoleApi
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A [ReadView] against the `slice()` it replaces on ART (the plain tier: no multi-release FFM, no `--add-opens`), for the
 * write-into and `readText` of a 1 KiB and a 64 KiB range of a direct base.
 *
 * ./gradlew connectedBenchmarkAndroidTest
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.ditchoom.buffer.AndroidReadViewBenchmark
 */
@OptIn(ExperimentalBlackHoleApi::class)
@RunWith(AndroidJUnit4::class)
@LargeTest
class AndroidReadViewBenchmark {
    @get:Rule
    val benchmarkRule = BenchmarkRule()

    private val from = 24
    private val view = ReadView()

    private fun base(length: Int): PlatformBuffer {
        val base = BufferFactory.Default.allocate((from + length + from).bytes)
        val body = "abcdefghijklmnopqrstuvwxyz0123456789".repeat(length / 36 + 1).substring(0, length)
        base.writeText("p".repeat(from) + body + "s".repeat(from))
        base.resetForRead()
        return base
    }

    private fun writeView(length: Int) {
        val base = base(length)
        val sink = BufferFactory.Default.allocate((length + 64).bytes)
        benchmarkRule.measureRepeated {
            sink.position(0)
            view.over(base, from, length) { sink.write(it) }
            BlackHole.consume(sink.position())
        }
    }

    private fun writeSlice(length: Int) {
        val base = base(length)
        val sink = BufferFactory.Default.allocate((length + 64).bytes)
        benchmarkRule.measureRepeated {
            sink.position(0)
            sink.write(base.slice(from, length))
            BlackHole.consume(sink.position())
        }
    }

    private fun textView(length: Int) {
        val base = base(length)
        benchmarkRule.measureRepeated { BlackHole.consume(view.over(base, from, length) { it.readText(length) }) }
    }

    private fun textSlice(length: Int) {
        val base = base(length)
        benchmarkRule.measureRepeated { BlackHole.consume(base.slice(from, length).readText(length)) }
    }

    @Test fun writeView1K() = writeView(1024)

    @Test fun writeSlice1K() = writeSlice(1024)

    @Test fun writeView64K() = writeView(65536)

    @Test fun writeSlice64K() = writeSlice(65536)

    @Test fun textView1K() = textView(1024)

    @Test fun textSlice1K() = textSlice(1024)

    @Test fun textView64K() = textView(65536)

    @Test fun textSlice64K() = textSlice(65536)
}
