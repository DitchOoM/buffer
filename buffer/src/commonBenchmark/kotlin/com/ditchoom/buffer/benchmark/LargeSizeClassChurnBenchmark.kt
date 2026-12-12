package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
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
import kotlinx.benchmark.TearDown
import kotlinx.benchmark.Warmup

/**
 * Same-size acquire/release churn at sizes around and above 1 MiB, the shape a receive buffer sized from a
 * socket's autotuned buffer takes. At 8 KiB (below the class change) it is the control: the hit path must not
 * slow. Above 1 MiB a non-power-of-two size missed the pool on every acquire before the fine size classes.
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.MICROSECONDS)
open class LargeSizeClassChurnBenchmark {
    @Param("8192", "1048576", "2621440", "6291456", "17825821")
    var size: Int = 0

    private lateinit var single: BufferPool
    private lateinit var multi: BufferPool

    // A pool that caches nothing: every acquire of 1350 B misses after scanning every bucket above its class.
    private lateinit var emptySingle: BufferPool
    private lateinit var emptyMulti: BufferPool

    @Setup
    fun setup() {
        emptySingle = BufferPool(threadingMode = ThreadingMode.SingleThreaded, maxPoolSize = 0, factory = BufferFactory.managed())
        emptyMulti = BufferPool(threadingMode = ThreadingMode.MultiThreaded, maxPoolSize = 0, factory = BufferFactory.managed())
        single = BufferPool(threadingMode = ThreadingMode.SingleThreaded, maxPoolSize = 8, factory = BufferFactory.managed())
        multi = BufferPool(threadingMode = ThreadingMode.MultiThreaded, maxPoolSize = 8, factory = BufferFactory.managed())
    }

    @TearDown
    fun tearDown() {
        println("hit-rate size=$size single=${single.stats()} multi=${multi.stats()}")
        single.clear()
        multi.clear()
    }

    @Benchmark
    fun singleThreaded(): Int {
        val buffer = single.acquire(size.bytes)
        val capacity = buffer.capacity
        single.release(buffer)
        return capacity
    }

    @Benchmark
    fun multiThreaded(): Int {
        val buffer = multi.acquire(size.bytes)
        val capacity = buffer.capacity
        multi.release(buffer)
        return capacity
    }

    @Benchmark
    fun smallMissSingleThreaded(): Int {
        val buffer = emptySingle.acquire(1350.bytes)
        val capacity = buffer.capacity
        emptySingle.release(buffer)
        return capacity
    }

    @Benchmark
    fun smallMissMultiThreaded(): Int {
        val buffer = emptyMulti.acquire(1350.bytes)
        val capacity = buffer.capacity
        emptyMulti.release(buffer)
        return capacity
    }
}
