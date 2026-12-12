package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.withNativeAddress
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
 * `withNativeAddress` on a direct buffer (zero-copy: the address is read, nothing is copied) against a heap buffer
 * (staged: the bytes are copied into a native scratch and the block sees that copy). The block only reads the address,
 * so the numbers are the cost of obtaining the view.
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
open class WithNativeAddressBenchmark {
    @Param("64", "1024", "16384", "262144")
    var size: Int = 0

    private lateinit var direct: PlatformBuffer
    private lateinit var heap: PlatformBuffer

    @Setup
    fun setup() {
        direct = BufferFactory.Default.allocate(size.bytes)
        heap = BufferFactory.managed().allocate(size.bytes)
    }

    @Benchmark
    fun directZeroCopy(): Long = direct.withNativeAddress { address, length -> address + length }

    @Benchmark
    fun heapStaged(): Long = heap.withNativeAddress { address, length -> address + length }
}
