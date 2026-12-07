@file:Suppress("MagicNumber")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.*
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup
import java.util.concurrent.TimeUnit

/**
 * Four length-prefixed fields copied out of a request buffer (pg-param-bench's shape): a slice()
 * view per field, against a ByteRange per field, against a scoped withRange view.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class SliceViewBenchmark {
    @Param("16", "256", "4096")
    var size: Int = 0

    @Param("direct", "heap")
    var kind: String = "direct"

    private lateinit var req: PlatformBuffer
    private lateinit var out: PlatformBuffer

    @Setup
    fun setup() {
        val f = if (kind == "heap") BufferFactory.managed() else BufferFactory.Default
        req = f.allocate(4 * size)
        repeat(4 * size) { req.writeByte('a'.code.toByte()) }
        out = f.allocate(4 * size + 64)
    }

    @Benchmark
    fun sliceView(): Int {
        out.resetForWrite()
        req.position(0)
        req.setLimit(4 * size)
        for (i in 0 until 4) {
            val v = req.readBytes(size)
            out.writeInt(v.remaining())
            out.write(v)
        }
        return out.position()
    }

    @Benchmark
    fun byteRange(): Int {
        out.resetForWrite()
        req.position(0)
        req.setLimit(4 * size)
        for (i in 0 until 4) {
            val r = req.readRange(size)
            out.writeInt(r.length)
            out.write(req, r)
        }
        return out.position()
    }

    @Benchmark
    fun scopedRange(): Int {
        out.resetForWrite()
        req.position(0)
        req.setLimit(4 * size)
        for (i in 0 until 4) {
            val r = req.readRange(size)
            out.writeInt(r.length)
            req.withRange(r) { out.write(it) }
        }
        return out.position()
    }
}
