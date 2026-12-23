@file:Suppress("MagicNumber")
@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.LoopView
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.hashRange
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.regionEquals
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
 * Reads over 4 KiB of each kind of memory. `alone`: the process has only ever read that kind
 * (and, in [lookUpLines], its deterministic keys). `mixed`: every operation has first
 * run over the other kinds too, a deterministic one every tenth time, so the JIT compiles the shared code for all of them: a program
 * that reads its data from ordinary buffers and keeps something in a deterministic one. Each kind has its own copy of the loops, so
 * it is this library's code that sees several kinds, not the call in the loop: a call that has seen three or more classes costs about
 * 2 ns by itself, whatever the buffer does. `slice` is a slice of a pooled buffer, `lent` is a pooled buffer read through a
 * [LoopView], as a loop callback's codec reads it.
 *   ./gradlew :buffer:jmh -PjmhArgs="ScanInCompanyBenchmark -prof gc"
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 300, timeUnit = TimeUnit.MILLISECONDS)
@Fork(3)
open class ScanInCompanyBenchmark {
    @Param("heap", "direct", "deterministic", "pooled", "slice", "lent")
    var memory: String = ""

    @Param("alone", "mixed")
    var company: String = ""

    private lateinit var memoryOfSource: ReadWriteBuffer
    private lateinit var source: ReadBuffer
    private lateinit var destination: ReadWriteBuffer
    private lateinit var keys: ReadWriteBuffer

    private val payload = ByteArray(FRAME)

    private fun make(memory: String): ReadWriteBuffer {
        val buffer =
            when (memory) {
                "heap" -> BufferFactory.managed().allocate(SIZE.bytes)
                "direct" -> BufferFactory.Default.allocate(SIZE.bytes)
                "deterministic" -> BufferFactory.deterministic().allocate(SIZE.bytes)
                else -> BufferPool.io.acquire(SIZE.bytes)
            }
        for (i in 0 until SIZE) buffer.writeByte(if (i % LINE == LINE - 1) NEWLINE else (i % LINE + 64).toByte())
        buffer.position(0)
        buffer.setLimit(SIZE)
        return buffer
    }

    private fun release(buffer: ReadWriteBuffer) {
        if (buffer is PlatformBuffer) buffer.freeNativeMemory()
    }

    @Setup
    fun setup() {
        if (company == "mixed") {
            val (heap, direct, pooled, deterministic) =
                listOf("heap", "direct", "pooled", "deterministic").map { make(it) to make(it) }
            var sum = 0L
            repeat(4_000) { round ->
                sum += overHeap(heap.first, heap.second, payload) + overDirect(direct.first, direct.second, payload)
                sum += overPooled(pooled.first, pooled.second, payload)
                if (round % 10 == 0) sum += overDeterministic(deterministic.first, deterministic.second, payload)
            }
            check(sum != 1L)
            for ((from, to) in listOf(heap, direct, pooled, deterministic)) {
                release(from)
                release(to)
            }
        }
        memoryOfSource = make(memory)
        source =
            when (memory) {
                "lent" -> LoopView().apply { lend(memoryOfSource) }
                "slice" -> (memoryOfSource as PlatformBuffer).slice()
                else -> memoryOfSource
            }
        destination = make(memory)
        keys = make("deterministic")
    }

    @TearDown
    fun tearDown() {
        release(memoryOfSource)
        release(destination)
        release(keys)
    }

    /** `get(index)` byte by byte. */
    @Benchmark
    fun getByte(): Long = bytesOf(source)

    /** `getLong(index)`, eight bytes at a time. */
    @Benchmark
    fun getLong(): Long = longsOf(source)

    /** `indexOf` of a byte that is not there. */
    @Benchmark
    fun indexOfMiss(): Int = missOf(source)

    /** `indexOf` line by line, 16 bytes each. */
    @Benchmark
    fun indexOfLines(): Int = linesOf(source)

    /** What a parser with a table does: finds each line, hashes it and compares it with a key kept in a deterministic buffer. */
    @Benchmark
    fun lookUpLines(): Long = lookedUp(source, keys)

    /** `hashRange` of the whole. */
    @Benchmark
    fun hashRange(): Long = hashOf(source)

    /** `regionEquals` of the whole with the same bytes in a buffer of the same kind. */
    @Benchmark
    fun regionEquals(): Boolean = source.regionEquals(0, destination, 0, SIZE)

    /** `hashCode()` of the whole, the 31-multiplier hash over every byte. */
    @Benchmark
    fun contentHashCode(): Int = hashCodeOf(source)

    /** `write(buffer)` into a buffer of the same kind. */
    @Benchmark
    fun copy(): Int = copyOf(source, destination)

    /** A decoder: 64 frames, each four single `readByte()` for its header, then its payload in one `readInto`. */
    @Benchmark
    fun decodeFrames(): Long = framesOf(source, payload)

    private companion object {
        const val SIZE = 4096
        const val LINE = 16
        const val NEWLINE: Byte = 10
        const val FRAME = 64
        const val HEADER = 4

        /** Every operation once. Each of the four below holds a copy, so no call in them ever sees a second kind of buffer. */
        inline fun allOf(
            from: ReadWriteBuffer,
            to: ReadWriteBuffer,
            payload: ByteArray,
        ): Long =
            bytesOf(from) + longsOf(from) + missOf(from) + linesOf(from) + hashOf(from) + copyOf(from, to) +
                framesOf(from, payload)

        fun overHeap(
            from: ReadWriteBuffer,
            to: ReadWriteBuffer,
            payload: ByteArray,
        ): Long = allOf(from, to, payload)

        fun overDirect(
            from: ReadWriteBuffer,
            to: ReadWriteBuffer,
            payload: ByteArray,
        ): Long = allOf(from, to, payload)

        fun overPooled(
            from: ReadWriteBuffer,
            to: ReadWriteBuffer,
            payload: ByteArray,
        ): Long = allOf(from, to, payload)

        fun overDeterministic(
            from: ReadWriteBuffer,
            to: ReadWriteBuffer,
            payload: ByteArray,
        ): Long = allOf(from, to, payload)

        inline fun bytesOf(buffer: ReadBuffer): Long {
            var sum = 0L
            for (i in 0 until SIZE) sum += buffer[i]
            return sum
        }

        inline fun longsOf(buffer: ReadBuffer): Long {
            var sum = 0L
            var i = 0
            while (i < SIZE) {
                sum += buffer.getLong(i)
                i += 8
            }
            return sum
        }

        inline fun missOf(buffer: ReadBuffer): Int {
            buffer.position(0)
            return buffer.indexOf(1.toByte())
        }

        inline fun linesOf(buffer: ReadBuffer): Int {
            var at = 0
            var lines = 0
            while (at < SIZE) {
                buffer.position(at)
                at += buffer.indexOf(NEWLINE) + 1
                lines++
            }
            return lines
        }

        inline fun lookedUp(
            buffer: ReadBuffer,
            keys: ReadBuffer,
        ): Long {
            var at = 0
            var sum = 0L
            while (at < SIZE) {
                buffer.position(at)
                val length = buffer.indexOf(NEWLINE)
                sum += buffer.hashRange(at, length)
                if (buffer.regionEquals(at, keys, 0, length)) sum++
                at += length + 1
            }
            return sum
        }

        inline fun framesOf(
            buffer: ReadBuffer,
            payload: ByteArray,
        ): Long {
            buffer.position(0)
            var sum = 0L
            repeat(SIZE / FRAME) {
                repeat(HEADER) { sum = sum * 31 + buffer.readByte() }
                buffer.readInto(payload, 0, FRAME - HEADER)
                sum += payload[0]
            }
            return sum
        }

        inline fun hashOf(buffer: ReadBuffer): Long = buffer.hashRange(0, SIZE)

        inline fun hashCodeOf(buffer: ReadBuffer): Int {
            buffer.position(0)
            return buffer.hashCode()
        }

        inline fun copyOf(
            from: ReadBuffer,
            to: ReadWriteBuffer,
        ): Int {
            from.position(0)
            to.position(0)
            to.write(from)
            return to.position()
        }
    }
}
