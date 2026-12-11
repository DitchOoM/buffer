package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.readNumberWithByteSize
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.writeNumberOfByteSize
import com.ditchoom.buffer.writeUInt
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State

/**
 * Members-to-extensions A/B on every platform: the moved hot sites over one 1 KiB direct buffer. The same
 * source builds against members (base) and extensions (the imports are the only difference), so each
 * row is one call shape (dispatch) at a time. `readIntLoop` is the unchanged member control.
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
open class B1ExtensionBenchmark {
    private lateinit var buf: PlatformBuffer

    @Setup
    fun setup() {
        buf = BufferFactory.Default.allocate(1024.bytes)
        repeat(1024) { buf.writeByte((it * 31).toByte()) }
    }

    @Benchmark
    fun readIntLoop(): Long {
        buf.position(0)
        buf.setLimit(1024)
        var s = 0L
        while (buf.remaining() >= 4) s += buf.readInt()
        return s
    }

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

    @Benchmark
    fun writeNumber3Loop(): Int {
        buf.resetForWrite()
        var i = 0L
        while (buf.remaining() >= 3) buf.writeNumberOfByteSize(i++, 3)
        return buf.position()
    }
}
