@file:Suppress("MagicNumber")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.readNumberWithByteSize
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.writeUInt
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup
import java.util.concurrent.TimeUnit

/**
 * B1 prototype A/B: the same source compiles against members (base) and extensions (B1), through the
 * wildcard import. 1 KiB per op on BufferFactory.Default.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class B1aExtensionBenchmark {
    private lateinit var buf: PlatformBuffer

    @Setup
    fun setup() {
        buf = BufferFactory.Default.allocate(1024)
        repeat(1024) { buf.writeByte((it * 31).toByte()) }
    }

    /** Site 1: the member readInt loop (unchanged control). */
    @Benchmark
    fun readIntLoop(): Long {
        buf.position(0)
        buf.setLimit(1024)
        var s = 0L
        while (buf.remaining() >= 4) s += buf.readInt()
        return s
    }

    /** Site 2: readUShort, member in base, inline extension in B1. */
    @Benchmark
    fun readUShortLoop(): Long {
        buf.position(0)
        buf.setLimit(1024)
        var s = 0L
        while (buf.remaining() >= 2) s += buf.readUShort().toLong()
        return s
    }

    @Benchmark
    fun writeUIntLoop(): Int {
        buf.resetForWrite()
        var i = 0
        while (buf.remaining() >= 4) buf.writeUInt((i++).toUInt())
        return buf.position()
    }

    @Benchmark
    fun readNumber3Loop(): Long {
        buf.position(0)
        buf.setLimit(1023)
        var s = 0L
        while (buf.remaining() >= 3) s += buf.readNumberWithByteSize(3)
        return s
    }
}
