@file:Suppress("MagicNumber")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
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
import org.openjdk.jmh.annotations.TearDown
import org.openjdk.jmh.annotations.Warmup
import java.util.concurrent.TimeUnit

/**
 * WebSocket masking per frame: `xorMaskCopy` (mask while copying a payload) and `xorMask` (unmask in
 * place), at a small frame, a 4 KiB frame and 64 KiB. `mixed` puts the source in the other byte order.
 * Run with `-prof gc` for B/op, and `-jvmArgsAppend -XX:TieredStopAtLevel=1` for C1:
 *   ./gradlew :buffer:jmh -PjmhArgs="XorMaskFrameBenchmark -prof gc"
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class XorMaskFrameBenchmark {
    @Param("125", "4096", "65536")
    var size: Int = 0

    @Param("heap", "direct")
    var memory: String = ""

    @Param("same", "mixed")
    var orders: String = ""

    private lateinit var source: PlatformBuffer
    private lateinit var destination: PlatformBuffer

    @Setup
    fun setup() {
        val factory = if (memory == "heap") BufferFactory.managed() else BufferFactory.Default
        val sourceOrder = if (orders == "same") ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN
        source = factory.allocate(size.bytes, sourceOrder)
        destination = factory.allocate(size.bytes, ByteOrder.BIG_ENDIAN)
        for (i in 0 until size) source.writeByte(i.toByte())
    }

    @TearDown
    fun tearDown() {
        source.freeNativeMemory()
        destination.freeNativeMemory()
    }

    @Benchmark
    fun xorMaskCopy(): Byte {
        source.position(0)
        destination.resetForWrite()
        destination.xorMaskCopy(source, MASK, 1)
        return destination[0]
    }

    @Benchmark
    fun xorMask(): Byte {
        destination.resetForWrite()
        destination.xorMask(MASK, 3)
        return destination[0]
    }

    private companion object {
        const val MASK = 0x37FA213D
    }
}
