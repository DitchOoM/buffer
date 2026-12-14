@file:Suppress("MagicNumber")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup
import java.util.concurrent.TimeUnit

/**
 * The shared io pool's acquire and release of one buffer of a given size, touched at both ends: a 2 KiB connection buffer
 * (a small class, not a 64 KiB run), a 16 KiB one, a full run, and a 128 KiB adaptive read (a pooled class, not a fresh
 * native allocation that goes straight back to the factory).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class IoPoolClassesBenchmark {
    @Param("2048", "16384", "65536", "131072")
    var size = 0

    @Benchmark
    fun acquireTouchRelease(): Int {
        val pool = BufferPool.io
        val buffer = pool.acquire(size.bytes)
        buffer.writeByte(1)
        buffer.set(size - 1, 2.toByte())
        val capacity = buffer.capacity
        pool.release(buffer)
        return capacity
    }
}
