package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.managed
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
import java.nio.ByteBuffer

/**
 * `moveWithin` / `compact` against what a caller would otherwise write: `ByteBuffer.compact()` (the JDK's own memmove)
 * and the by-index word loop. Moves a window of `size` bytes down by 3 (overlapping) per call.
 *
 * Run with: ./gradlew :buffer:jvmBenchmarkBenchmark -Pbenchmark.filter=MoveCompact
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
open class MoveCompactBenchmark {
    @Param("64", "1024", "16384", "262144")
    var size: Int = 0

    private lateinit var direct: PlatformBuffer
    private lateinit var heap: PlatformBuffer
    private lateinit var deterministic: PlatformBuffer
    private lateinit var jdkDirect: ByteBuffer
    private lateinit var jdkHeap: ByteBuffer

    @Setup
    fun setup() {
        direct = BufferFactory.Default.allocate((size + 8).bytes)
        heap = BufferFactory.managed().allocate((size + 8).bytes)
        deterministic = BufferFactory.deterministic().allocate((size + 8).bytes)
        jdkDirect = ByteBuffer.allocateDirect(size + 8)
        jdkHeap = ByteBuffer.allocate(size + 8)
    }

    @Benchmark
    fun moveWithinDefault() = direct.moveWithin(3, 0, size)

    @Benchmark
    fun moveWithinHeap() = heap.moveWithin(3, 0, size)

    @Benchmark
    fun moveWithinDeterministic() = deterministic.moveWithin(3, 0, size)

    @Benchmark
    fun byIndexLoopDefault(): Int {
        var i = 0
        while (size - i >= 8) {
            direct[i] = direct.getLong(3 + i)
            i += 8
        }
        while (i < size) {
            direct[i] = direct[3 + i]
            i++
        }
        return i
    }

    @Benchmark
    fun compactDefault(): Int {
        direct.setLimit(size + 3)
        direct.position(3)
        direct.compact()
        return direct.position()
    }

    @Benchmark
    fun jdkCompactDirect(): Int {
        jdkDirect.limit(size + 3).position(3)
        jdkDirect.compact()
        return jdkDirect.position()
    }

    @Benchmark
    fun jdkCompactHeap(): Int {
        jdkHeap.limit(size + 3).position(3)
        jdkHeap.compact()
        return jdkHeap.position()
    }
}
