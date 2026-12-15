@file:OptIn(InternalBufferApi::class)
@file:Suppress("MagicNumber")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOf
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
 * The cost of sealing a small value into one right-sized buffer (`compactBelow`) against keeping it in its pool run, and both against a pool of 8 KiB links,
 * for a value that is sent at once ([sendAtOnce]: seal, walk the runs, close) and for one that is held in a queue and
 * closed later ([heldThenClosed]: a ring of 256 values). Bytes arrive by bulk write, the cheapest encode there is, so
 * the copy is as large a share of the work as it will ever be.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
open class ChainCompactBenchmark {
    @Param("64", "512", "4096", "16384", "65536")
    var bytes: Int = 0

    /** Bytes below which a value is compacted at seal; 0 never compacts. */
    @Param("0", "1024", "4096", "16384")
    var compactBelow: Int = 0

    /** `io`: BufferPool.io; `links8k`: a pool of 8 KiB links (the former `EncodeLinks`), which never compacts. */
    @Param("io")
    var poolKind: String = "io"

    private lateinit var chain: ChainedWriteBuffer
    private lateinit var source: PlatformBuffer
    private val ring = arrayOfNulls<ByteSegments>(RING)
    private var next = 0

    @Setup
    fun setup() {
        val pool = if (poolKind == "io") BufferPool.io else BufferPool(ThreadingMode.MultiThreaded, defaultBufferSize = 8.KiB)
        chain = ChainedWriteBuffer(pool, compactBelow = compactBelow.bytes)
        source = BufferFactory.Default.allocate(bytes.bytes)
        repeat(bytes) { source.writeByte((it % 127).toByte()) }
    }

    private fun seal(): ByteSegments {
        source.resetForRead()
        chain.write(source)
        return byteSegmentsOf(chain.sealHandle())
    }

    @Benchmark
    fun sendAtOnce(): Int {
        val segments = seal()
        var sum = 0
        segments.forEachRun { sum += it.remaining() }
        segments.close()
        return sum
    }

    @Benchmark
    fun heldThenClosed(): Int {
        val segments = seal()
        val old = ring[next]
        ring[next] = segments
        next = (next + 1) and (RING - 1)
        var sum = 0
        if (old != null) {
            old.forEachRun { sum += it.remaining() }
            old.close()
        }
        return sum
    }

    private companion object {
        const val RING = 256
    }
}
