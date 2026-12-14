@file:OptIn(InternalBufferApi::class)
@file:Suppress("MagicNumber")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.variableByteSizeInt
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeVariableByteInteger
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OperationsPerInvocation
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.TearDown
import org.openjdk.jmh.annotations.Warmup
import java.util.concurrent.TimeUnit

/**
 * The floor the small-message library overhead is judged against: an MQTT QoS 0 PUBLISH (fixed header, variable-byte
 * length, topic, payload) encoded straight into a run that is already acquired: no handle, no table, no seal. And the
 * burst forms: [BURST] messages each sealed on their own (what a send does today), [BURST] messages into one chain
 * sealed once (the direct-append shape: one handle for the burst), and [BURST] messages into one bare buffer.
 * Per message: every burst benchmark divides by [BURST].
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class SmallFloorBenchmark {
    @Param("64", "512")
    var payload = 0

    private val topic = "sensors/building-7/floor-3/temperature"
    private lateinit var source: PlatformBuffer
    private lateinit var pool: BufferPool
    private lateinit var run: ReadWriteBuffer
    private lateinit var burstRun: ReadWriteBuffer
    private lateinit var chain: ChainedWriteBuffer

    @Setup
    fun setup() {
        source = BufferFactory.Default.allocate(payload.bytes).also { b -> repeat(payload) { b.writeByte(it.toByte()) } }
        pool = BufferPool(maxPoolSize = 64, defaultBufferSize = 65536.bytes)
        run = pool.acquire(4096.bytes)
        burstRun = pool.acquire((BURST * (payload + 64)).bytes)
        chain = ChainedWriteBuffer(pool)
    }

    @TearDown
    fun tearDown() {
        pool.release(run)
        pool.release(burstRun)
        chain.release()
        pool.trim()
    }

    private fun body(out: WriteBuffer) {
        val at = out.position()
        out.writeShort(0)
        val n = out.position()
        out.writeText(topic)
        out.set(at, (out.position() - n).toShort())
        source.position(0)
        out.write(source)
    }

    /** The floor: the whole message into a run that is already in hand. Fixed header, length, body. */
    @Benchmark
    fun floor(): Int {
        run.resetForWrite()
        val length = 2 + topic.length + payload
        run.writeByte(0x30)
        run.writeVariableByteInteger(length)
        body(run)
        return run.position()
    }

    /** [BURST] messages into one bare run: the floor per message in a burst. */
    @Benchmark
    @OperationsPerInvocation(BURST)
    fun floorBurst(): Int {
        burstRun.resetForWrite()
        val length = 2 + topic.length + payload
        repeat(BURST) {
            burstRun.writeByte(0x30)
            burstRun.writeVariableByteInteger(length)
            body(burstRun)
        }
        return burstRun.position()
    }

    /** [BURST] messages, each reserved, settled and sealed on its own, as a send does today. */
    @Benchmark
    @OperationsPerInvocation(BURST)
    fun sealEach(): Int {
        var sum = 0
        repeat(BURST) { sum += sealOne() }
        return sum
    }

    private fun sealOne(): Int {
        val slot = chain.reserve(5)
        body(chain)
        val length = chain.bytesAfter(slot)
        chain.settle(slot, 1 + variableByteSizeInt(length)) {
            it.writeByte(0x30)
            it.writeVariableByteInteger(length)
        }
        return chain.drain()
    }

    /** [BURST] messages into one chain, one seal: one handle covers the burst (the direct-append shape). */
    @Benchmark
    @OperationsPerInvocation(BURST)
    fun sealOnce(): Int {
        repeat(BURST) {
            val slot = chain.reserve(5)
            body(chain)
            val length = chain.bytesAfter(slot)
            chain.settle(slot, 1 + variableByteSizeInt(length)) {
                it.writeByte(0x30)
                it.writeVariableByteInteger(length)
            }
        }
        return chain.drain()
    }

    private fun appendExact(out: WriteBuffer) {
        val length = 2 + topic.length + payload
        out.writeByte(0x30)
        out.writeVariableByteInteger(length)
        body(out)
    }

    /** Exact size known (WireSize.Exact): header, length, body straight into the chain, each message sealed on its own. */
    @Benchmark
    @OperationsPerInvocation(BURST)
    fun sealEachExact(): Int {
        var sum = 0
        repeat(BURST) {
            appendExact(chain)
            sum += chain.drain()
        }
        return sum
    }

    /** Exact size known, [BURST] messages appended into one chain, one seal for the burst: the direct-append path. */
    @Benchmark
    @OperationsPerInvocation(BURST)
    fun appendOnceExact(): Int {
        repeat(BURST) { appendExact(chain) }
        return chain.drain()
    }

    companion object {
        const val BURST = 100
    }
}
