package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.writeString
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
 * `writeString` through a [WriteBuffer] that only delegates (a plain wrapper, none of the text machinery) against the
 * same text written to the buffer itself. The wrapper is what a writer in front of another buffer is.
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
open class WrappedWriteTextBenchmark {
    private class Plain(
        private val inner: PlatformBuffer,
    ) : WriteBuffer by inner

    private lateinit var asciiSmall: String
    private lateinit var asciiMedium: String
    private lateinit var cjkSmall: String
    private lateinit var emojiSmall: String
    private lateinit var direct: PlatformBuffer
    private lateinit var wrapped: WriteBuffer
    private lateinit var inner: PlatformBuffer

    @Setup
    fun setup() {
        asciiSmall = "sensors/building-7/floor-3/room-12/temperature".repeat(1)
        asciiMedium = "sensors/building-7/floor-3/room-12/temperature".repeat(23)
        cjkSmall = "é世ü界".repeat(16)
        emojiSmall = "😀".repeat(16)
        direct = BufferFactory.Default.allocate(16384.bytes)
        inner = BufferFactory.Default.allocate(16384.bytes)
        wrapped = Plain(inner)
    }

    private fun viaWrapper(text: String): Int {
        inner.position(0)
        wrapped.writeString(text)
        return inner.position()
    }

    @Benchmark fun wrappedAsciiSmall(): Int = viaWrapper(asciiSmall)

    @Benchmark fun wrappedAsciiMedium(): Int = viaWrapper(asciiMedium)

    @Benchmark fun wrappedCjkSmall(): Int = viaWrapper(cjkSmall)

    @Benchmark fun wrappedEmojiSmall(): Int = viaWrapper(emojiSmall)

    /** The control: no wrapper, the path this change does not touch. */
    @Benchmark fun directAsciiSmall(): Int {
        direct.position(0)
        direct.writeString(asciiSmall)
        return direct.position()
    }
}
