@file:OptIn(InternalBufferApi::class)
@file:Suppress("MagicNumber")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.toNativeData
import com.ditchoom.buffer.variableByteSizeInt
import com.ditchoom.buffer.writeVariableByteInteger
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
import java.net.InetSocketAddress
import java.net.StandardSocketOptions
import java.nio.ByteBuffer
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.TimeUnit

/** A TCP loopback pair whose reader thread drains and discards: a real send path, one syscall per write call. */
internal class Loopback {
    private val server = ServerSocketChannel.open().bind(InetSocketAddress("127.0.0.1", 0))
    val client: SocketChannel = SocketChannel.open(server.localAddress)
    private val peer = server.accept()
    private val drain =
        Thread {
            val sink = ByteBuffer.allocateDirect(1 shl 20)
            try {
                while (peer.read(sink.clear()) >= 0) Unit
            } catch (_: java.io.IOException) {
                // closed by teardown
            }
        }.apply {
            isDaemon = true
            start()
        }

    init {
        client.setOption(StandardSocketOptions.TCP_NODELAY, true)
    }

    var syscalls = 0L

    fun write(buffer: ByteBuffer) {
        while (buffer.hasRemaining()) {
            client.write(buffer)
            syscalls++
        }
    }

    /** One gathering write per call, at most IOV_MAX (1024) buffers each, looped until all are sent. */
    fun writeGathered(
        buffers: Array<ByteBuffer>,
        count: Int,
    ) {
        var first = 0
        while (first < count) {
            val n = minOf(IOV_MAX, count - first)
            client.write(buffers, first, n)
            syscalls++
            while (first < count && !buffers[first].hasRemaining()) first++
        }
    }

    fun close() {
        client.close()
        peer.close()
        server.close()
        drain.join(1000)
    }

    companion object {
        const val IOV_MAX = 1024
    }
}

internal fun ReadBuffer.byteBuffer(): ByteBuffer = toNativeData().byteBuffer

/**
 * M5 on a real socket: a variable-width prefix in front head-room (one link, one write) against a
 * prepended prefix piece (two writes, or one gathering write) and against size-first (one write).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class ChainPrefixSendBenchmark {
    @Param("20", "200", "2048", "65536")
    var body = 0

    private lateinit var net: Loopback
    private lateinit var source: PlatformBuffer
    private lateinit var pool: BufferPool
    private lateinit var chain: ChainedWriteBuffer
    private val pair = arrayOfNulls<ByteBuffer>(2)

    @Setup
    fun setup() {
        net = Loopback()
        source = BufferFactory.Default.allocate(body.bytes).also { b -> repeat(body) { b.writeByte(it.toByte()) } }
        pool = BufferPool(maxPoolSize = 64, defaultBufferSize = (65536 + 64).bytes)
        chain = ChainedWriteBuffer(pool)
    }

    @TearDown
    fun tearDown() {
        chain.release()
        pool.trim()
        net.close()
    }

    private fun writeBody() {
        source.position(0)
        chain.write(source)
    }

    @Benchmark
    fun headroom() {
        val slot = chain.reserve(5)
        writeBody()
        val n = chain.bytesAfter(slot)
        chain.settle(slot, 1 + variableByteSizeInt(n)) {
            it.writeByte(0x30)
            it.writeVariableByteInteger(n)
        }
        val segments = byteSegmentsOf(chain.sealHandle())
        segments.forEachRun { net.write(it.byteBuffer()) }
        segments.close()
    }

    @Benchmark
    fun prependedTwoWrites() {
        writeBody()
        val n = chain.position()
        val prefix = pool.acquire(5.bytes)
        prefix.writeByte(0x30)
        prefix.writeVariableByteInteger(n)
        prefix.resetForRead()
        val segments = byteSegmentsOf(chain.sealHandle())
        net.write(prefix.byteBuffer())
        segments.forEachRun { net.write(it.byteBuffer()) }
        pool.release(prefix)
        segments.close()
    }

    @Benchmark
    fun prependedGathered() {
        writeBody()
        val n = chain.position()
        val prefix = pool.acquire(5.bytes)
        prefix.writeByte(0x30)
        prefix.writeVariableByteInteger(n)
        prefix.resetForRead()
        val segments = byteSegmentsOf(chain.sealHandle())
        pair[0] = prefix.byteBuffer()
        segments.forEachRun { pair[1] = it.byteBuffer() }
        @Suppress("UNCHECKED_CAST")
        net.writeGathered(pair as Array<ByteBuffer>, 2)
        pool.release(prefix)
        segments.close()
    }

    @Benchmark
    fun sizeFirst() {
        val dest = pool.acquire((5 + body).bytes)
        dest.writeByte(0x30)
        dest.writeVariableByteInteger(body)
        source.position(0)
        dest.write(source)
        dest.resetForRead()
        net.write(dest.byteBuffer())
        pool.release(dest)
    }
}

/** M7: a value of [links] links of [linkSize] bytes sent by gathering writes, or coalesced into one buffer first. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class ChainGatherBenchmark {
    @Param("1", "2", "8", "16", "64", "1024", "2000")
    var links = 0

    @Param("64", "1024", "16384")
    var linkSize = 0

    private lateinit var net: Loopback
    private lateinit var pieces: Array<ByteBuffer>
    private lateinit var views: Array<ByteBuffer>
    private lateinit var coalesced: ByteBuffer

    @Setup
    fun setup() {
        net = Loopback()
        pieces = Array(links) { ByteBuffer.allocateDirect(linkSize) }
        views = Array(links) { pieces[it].duplicate() }
        coalesced = ByteBuffer.allocateDirect(links * linkSize)
    }

    @TearDown
    fun tearDown() = net.close()

    @Benchmark
    fun gathered() {
        for (i in 0 until links) views[i].clear()
        net.writeGathered(views, links)
    }

    @Benchmark
    fun coalesced() {
        coalesced.clear()
        for (i in 0 until links) coalesced.put(pieces[i].duplicate().clear())
        coalesced.flip()
        net.write(coalesced)
    }
}

/**
 * The move-or-link threshold: a 20-byte header plus a [payload]-byte piece from the caller,
 * copied into the chain's link or linked as a borrowed link, then sent with one gathering write.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class ChainLinkThresholdBenchmark {
    @Param("256", "1024", "4096", "65536")
    var payload = 0

    private lateinit var net: Loopback
    private lateinit var source: PlatformBuffer
    private lateinit var pool: BufferPool
    private lateinit var chain: ChainedWriteBuffer
    private val views = arrayOfNulls<ByteBuffer>(64)

    @Setup
    fun setup() {
        net = Loopback()
        source = BufferFactory.Default.allocate(payload.bytes).also { b -> repeat(payload) { b.writeByte(it.toByte()) } }
        pool = BufferPool(maxPoolSize = 64, defaultBufferSize = 16384.bytes)
        chain = ChainedWriteBuffer(pool)
    }

    @TearDown
    fun tearDown() {
        chain.release()
        pool.trim()
        net.close()
    }

    private fun send(): Int {
        val segments = byteSegmentsOf(chain.sealHandle())
        var n = 0
        segments.forEachRun { views[n++] = it.byteBuffer() }
        @Suppress("UNCHECKED_CAST")
        net.writeGathered(views as Array<ByteBuffer>, n)
        segments.close()
        return n
    }

    @Benchmark
    fun copied(): Int {
        repeat(5) { chain.writeInt(it) }
        source.position(0)
        chain.write(source)
        return send()
    }

    @Benchmark
    fun linked(): Int {
        repeat(5) { chain.writeInt(it) }
        source.position(0)
        chain.linkBorrowed(source)
        return send()
    }
}
