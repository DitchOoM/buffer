package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.ThreadingMode
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.TearDown
import kotlinx.benchmark.Warmup

/**
 * One pooled read buffer taken and given back, the socket read-path shape: the [BufferPool.acquire]
 * handle path against the [BufferPool.acquireRaw] path, on a multi-threaded pool (what a socket's
 * read source uses) and a single-threaded one. Run under `-prof gc` for bytes per op.
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
@OptIn(RawPoolApi::class)
open class RawPoolBenchmark {
    private val readSize = 16 * 1024

    private lateinit var multiThreaded: BufferPool
    private lateinit var singleThreaded: BufferPool
    private lateinit var io: BufferPool

    @Setup
    fun setup() {
        multiThreaded = BufferPool(ThreadingMode.MultiThreaded, factory = BufferFactory.Default)
        singleThreaded = BufferPool(ThreadingMode.SingleThreaded, factory = BufferFactory.Default)
        io = BufferPool.io
    }

    @TearDown
    fun tearDown() {
        multiThreaded.trim()
        singleThreaded.trim()
    }

    @Benchmark
    fun handleMultiThreaded(): Int = handle(multiThreaded)

    @Benchmark
    fun rawMultiThreaded(): Int = raw(multiThreaded)

    @Benchmark
    fun handleIo(): Int = handle(io)

    @Benchmark
    fun rawIo(): Int = raw(io)

    @Benchmark
    fun handleSingleThreaded(): Int = handle(singleThreaded)

    @Benchmark
    fun rawSingleThreaded(): Int = raw(singleThreaded)

    private fun handle(pool: BufferPool): Int {
        val buffer = pool.acquire(readSize.bytes) as PlatformBuffer
        val capacity = buffer.capacity
        buffer.freeNativeMemory()
        return capacity
    }

    private fun raw(pool: BufferPool): Int {
        val buffer = pool.acquireRaw(readSize.bytes)
        val capacity = buffer.capacity
        pool.releaseRaw(buffer)
        return capacity
    }
}
