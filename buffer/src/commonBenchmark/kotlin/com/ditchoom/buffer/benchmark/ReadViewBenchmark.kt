package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadView
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeText
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.Warmup

/**
 * A [ReadView] against the `slice()` it replaces, per message: a UTF-8 [readText] and a write into another buffer, of a 16 B,
 * 1 KiB and 64 KiB ASCII range, over a direct (`Default`) and a heap (`managed`) base. The view must not be slower.
 *
 *   ./gradlew :buffer:jvmBenchmark -PbenchmarkConfig=readView
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
open class ReadViewBenchmark {
    class Message(
        val base: PlatformBuffer,
        val length: Int,
    )

    private lateinit var messages: Array<Message>
    private lateinit var sink: PlatformBuffer
    private val view = ReadView()

    @Setup
    fun setup() {
        val lengths = intArrayOf(16, 1024, 65536)
        val factories = arrayOf(BufferFactory.Default, BufferFactory.managed())
        val alphabet = "abcdefghijklmnopqrstuvwxyz0123456789"
        messages =
            Array(factories.size * lengths.size) {
                val length = lengths[it % lengths.size]
                // Other bytes before and after, so the range is neither the whole base nor at its start.
                val base = factories[it / lengths.size].allocate((FROM + length + FROM).bytes)
                base.writeText("p".repeat(FROM) + alphabet.repeat(length / alphabet.length + 1).substring(0, length) + "s".repeat(FROM))
                base.resetForRead()
                Message(base, length)
            }
        sink = BufferFactory.Default.allocate((65536 + 64).bytes)
    }

    @Benchmark
    fun textViewDirect16(): String {
        val m = messages[0]
        return view.over(m.base, FROM, m.length) { it.readText(m.length) }
    }

    @Benchmark
    fun textSliceDirect16(): String {
        val m = messages[0]
        return m.base.slice(FROM, m.length).readText(m.length)
    }

    @Benchmark
    fun writeViewDirect16(): Int {
        val m = messages[0]
        sink.position(0)
        view.over(m.base, FROM, m.length) { sink.write(it) }
        return sink.position()
    }

    @Benchmark
    fun writeSliceDirect16(): Int {
        val m = messages[0]
        sink.position(0)
        sink.write(m.base.slice(FROM, m.length))
        return sink.position()
    }

    @Benchmark
    fun textViewDirect1K(): String {
        val m = messages[1]
        return view.over(m.base, FROM, m.length) { it.readText(m.length) }
    }

    @Benchmark
    fun textSliceDirect1K(): String {
        val m = messages[1]
        return m.base.slice(FROM, m.length).readText(m.length)
    }

    @Benchmark
    fun writeViewDirect1K(): Int {
        val m = messages[1]
        sink.position(0)
        view.over(m.base, FROM, m.length) { sink.write(it) }
        return sink.position()
    }

    @Benchmark
    fun writeSliceDirect1K(): Int {
        val m = messages[1]
        sink.position(0)
        sink.write(m.base.slice(FROM, m.length))
        return sink.position()
    }

    @Benchmark
    fun textViewDirect64K(): String {
        val m = messages[2]
        return view.over(m.base, FROM, m.length) { it.readText(m.length) }
    }

    @Benchmark
    fun textSliceDirect64K(): String {
        val m = messages[2]
        return m.base.slice(FROM, m.length).readText(m.length)
    }

    @Benchmark
    fun writeViewDirect64K(): Int {
        val m = messages[2]
        sink.position(0)
        view.over(m.base, FROM, m.length) { sink.write(it) }
        return sink.position()
    }

    @Benchmark
    fun writeSliceDirect64K(): Int {
        val m = messages[2]
        sink.position(0)
        sink.write(m.base.slice(FROM, m.length))
        return sink.position()
    }

    @Benchmark
    fun textViewHeap16(): String {
        val m = messages[3]
        return view.over(m.base, FROM, m.length) { it.readText(m.length) }
    }

    @Benchmark
    fun textSliceHeap16(): String {
        val m = messages[3]
        return m.base.slice(FROM, m.length).readText(m.length)
    }

    @Benchmark
    fun writeViewHeap16(): Int {
        val m = messages[3]
        sink.position(0)
        view.over(m.base, FROM, m.length) { sink.write(it) }
        return sink.position()
    }

    @Benchmark
    fun writeSliceHeap16(): Int {
        val m = messages[3]
        sink.position(0)
        sink.write(m.base.slice(FROM, m.length))
        return sink.position()
    }

    @Benchmark
    fun textViewHeap1K(): String {
        val m = messages[4]
        return view.over(m.base, FROM, m.length) { it.readText(m.length) }
    }

    @Benchmark
    fun textSliceHeap1K(): String {
        val m = messages[4]
        return m.base.slice(FROM, m.length).readText(m.length)
    }

    @Benchmark
    fun writeViewHeap1K(): Int {
        val m = messages[4]
        sink.position(0)
        view.over(m.base, FROM, m.length) { sink.write(it) }
        return sink.position()
    }

    @Benchmark
    fun writeSliceHeap1K(): Int {
        val m = messages[4]
        sink.position(0)
        sink.write(m.base.slice(FROM, m.length))
        return sink.position()
    }

    @Benchmark
    fun textViewHeap64K(): String {
        val m = messages[5]
        return view.over(m.base, FROM, m.length) { it.readText(m.length) }
    }

    @Benchmark
    fun textSliceHeap64K(): String {
        val m = messages[5]
        return m.base.slice(FROM, m.length).readText(m.length)
    }

    @Benchmark
    fun writeViewHeap64K(): Int {
        val m = messages[5]
        sink.position(0)
        view.over(m.base, FROM, m.length) { sink.write(it) }
        return sink.position()
    }

    @Benchmark
    fun writeSliceHeap64K(): Int {
        val m = messages[5]
        sink.position(0)
        sink.write(m.base.slice(FROM, m.length))
        return sink.position()
    }

    private companion object {
        const val FROM = 32
    }
}
