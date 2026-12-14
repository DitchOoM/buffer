@file:OptIn(InternalBufferApi::class)
@file:Suppress("MagicNumber", "TooManyFunctions")

package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.runCountOf
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.utf8Size
import com.ditchoom.buffer.variableByteSizeInt
import com.ditchoom.buffer.writeText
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
import java.util.concurrent.TimeUnit

// Unknown-size encodes, three ways (and the review's alternatives where they apply):
//   copy  — encode into a scratch buffer grown by doubling through the pool (GrowableWriteBuffer's
//           scheme), then copy into a destination sized from the result (FramedEncoder's second step);
//   exact — size first, encode once into an exact pooled buffer (the size-first pass);
//   chain — encode into a ChainedWriteBuffer of fixed pooled links, settle the prefix after the body.
// Every variant takes its buffers from a warm pool and returns them, so B/op is the steady state.

internal fun quicVarintSize(v: Long): Int =
    when {
        v < 64 -> 1
        v < 16_384 -> 2
        v < 1_073_741_824 -> 4
        else -> 8
    }

internal fun WriteBuffer.writeQuicVarint(v: Long) {
    when (quicVarintSize(v)) {
        1 -> writeByte(v.toByte())
        2 -> writeShort((0x4000 or v.toInt()).toShort())
        4 -> writeInt((0x80000000L or v).toInt())
        else -> writeLong(v or (3L shl 62))
    }
}

/** A grow-by-doubling scratch over pooled buffers: the copy baseline's encode target. */
internal class GrowingScratch(
    private val pool: BufferPool,
    initial: Int,
) {
    var buffer: ReadWriteBuffer = pool.acquire(initial.bytes)

    fun ensure(more: Int): ReadWriteBuffer {
        if (buffer.remaining() >= more) return buffer
        var size = buffer.capacity * 2
        while (size - buffer.position() < more) size *= 2
        val bigger = pool.acquire(size.bytes)
        buffer.resetForRead()
        bigger.write(buffer)
        pool.release(buffer)
        buffer = bigger
        return bigger
    }

    fun reset(initial: Int) {
        if (buffer.capacity > initial) {
            pool.release(buffer)
            buffer = pool.acquire(initial.bytes)
        }
        buffer.resetForWrite()
    }
}

internal fun ChainSeal.links(): Int =
    when (this) {
        is ChainSeal.Fits -> segments.runCountOf().also { segments.close() }
        is ChainSeal.TooLarge -> error("too large")
    }

/** Consumes a sealed chain as a gather write would: one look at each link. */
internal fun ChainedWriteBuffer.drain(): Int {
    val segments = byteSegmentsOf(sealHandle())
    var sum = segments.runCountOf()
    segments.forEachRun { sum += it.remaining() }
    segments.close()
    return sum
}

/** Case 1 / M1: MQTT-like QoS 0 publish, minimal variable-byte remaining length after the body. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class ChainMqttBenchmark {
    @Param("64", "512")
    var payload = 0

    private val topic = "sensors/building-7/floor-3/temperature"
    private lateinit var source: PlatformBuffer
    private lateinit var pool: BufferPool
    private lateinit var chain: ChainedWriteBuffer
    private lateinit var scratch: GrowingScratch

    @Setup
    fun setup() {
        source = BufferFactory.Default.allocate(payload.bytes).also { b -> repeat(payload) { b.writeByte(it.toByte()) } }
        pool = BufferPool(maxPoolSize = 64, defaultBufferSize = 8192.bytes)
        chain = ChainedWriteBuffer(pool)
        scratch = GrowingScratch(pool, 256)
    }

    @TearDown
    fun tearDown() {
        chain.release()
        pool.trim()
    }

    private fun body(out: WriteBuffer) {
        val at = out.position()
        out.writeShort(0)
        val n = out.position()
        out.writeText(topic)
        out.set(at, (out.position() - n).toShort()) // fixed-width topic length: back-patched
        source.position(0)
        out.write(source)
    }

    @Benchmark
    fun copy(): Int {
        scratch.reset(256)
        val s = scratch.ensure(2 + 3 * topic.length + payload)
        body(s)
        val length = s.position()
        val dest = pool.acquire((1 + variableByteSizeInt(length) + length).bytes)
        dest.writeByte(0x30)
        dest.writeVariableByteInteger(length)
        s.resetForRead()
        dest.write(s)
        val written = dest.position()
        pool.release(dest)
        return written
    }

    @Benchmark
    fun exact(): Int {
        val length = 2 + topic.utf8Size() + payload
        val dest = pool.acquire((1 + variableByteSizeInt(length) + length).bytes)
        dest.writeByte(0x30)
        dest.writeVariableByteInteger(length)
        body(dest)
        val written = dest.position()
        pool.release(dest)
        return written
    }

    @Benchmark
    fun chain(): Int {
        val slot = chain.reserve(5)
        body(chain)
        val length = chain.bytesAfter(slot)
        chain.settle(slot, 1 + variableByteSizeInt(length)) {
            it.writeByte(0x30)
            it.writeVariableByteInteger(length)
        }
        return chain.drain()
    }

    /** The review's alternative: the prefix as its own pooled piece in front of the body. */
    @Benchmark
    fun chainPrependedSegment(): Int {
        body(chain)
        val length = chain.position()
        val prefix = pool.acquire(5.bytes)
        prefix.writeByte(0x30)
        prefix.writeVariableByteInteger(length)
        val written = prefix.position() + chain.drain()
        pool.release(prefix)
        return written
    }
}

/** Case 3 / M3: UTF-8 text of unknown encoded length behind a variable-byte length prefix. */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class ChainTextBenchmark {
    @Param("ascii", "latin2", "cjk3", "emoji4")
    var kind = ""

    @Param("1024", "1048576")
    var chars = 0

    @Param("16384")
    var link = 0

    private lateinit var text: String
    private lateinit var pool: BufferPool
    private lateinit var chain: ChainedWriteBuffer
    private lateinit var contiguousTarget: PlatformBuffer

    @Setup
    fun setup() {
        val unit =
            when (kind) {
                "ascii" -> "The quick brown fox jumps over the lazy dog 0123456789. "
                "latin2" -> "Größenänderung prüfen ÄÖÜß éèêë ñ "
                "cjk3" -> "漢字かな交じり文の符号化試験。"
                else -> "😀🚀🎉👍🔥" // surrogate pairs, 4 bytes each
            }
        text =
            buildString { while (length < chars) append(unit) }.substring(0, chars).let {
                if (it.last().isHighSurrogate()) it.dropLast(1) + "x" else it
            }
        pool = BufferPool(maxPoolSize = 512, defaultBufferSize = link.bytes)
        chain = ChainedWriteBuffer(pool)
        contiguousTarget = BufferFactory.Default.allocate((3 * chars + 8).bytes)
    }

    @TearDown
    fun tearDown() {
        chain.release()
        pool.trim()
    }

    /** The M3 bar's reference: one writeText into one buffer already big enough, no prefix. */
    @Benchmark
    fun contiguous(): Int {
        contiguousTarget.resetForWrite()
        contiguousTarget.writeText(text)
        return contiguousTarget.position()
    }

    @Benchmark
    fun copy(): Int {
        val s = pool.acquire((3 * text.length).bytes) // upper bound: the measured-fastest sizing
        s.writeText(text)
        val length = s.position()
        val dest = pool.acquire((4 + length).bytes)
        dest.writeVariableByteInteger(length)
        s.resetForRead()
        dest.write(s)
        val written = dest.position()
        pool.release(dest)
        pool.release(s)
        return written
    }

    @Benchmark
    fun exact(): Int {
        val length = text.utf8Size()
        val dest = pool.acquire((4 + length).bytes)
        dest.writeVariableByteInteger(length)
        dest.writeText(text)
        val written = dest.position()
        pool.release(dest)
        return written
    }

    @Benchmark
    fun chain(): Int {
        val slot = chain.reserve(4)
        chain.writeText(text)
        val length = chain.bytesAfter(slot)
        chain.settle(slot, variableByteSizeInt(length)) { it.writeVariableByteInteger(length) }
        return chain.drain()
    }
}

/**
 * Case 2 / B4 / M4: a large body produced by a streaming encoder in 64 KiB pieces, size unknown
 * until the end. `exact` is the known-size path (a raw bitmap already in memory).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 2, jvmArgsAppend = ["-Xmx4g", "-XX:MaxDirectMemorySize=4g"])
open class ChainLargeBenchmark {
    @Param("4194304", "33554432")
    var size = 0

    @Param("8192", "16384", "65536")
    var link = 0

    private val piece = 65536
    private lateinit var source: PlatformBuffer
    private lateinit var pool: BufferPool
    private lateinit var linkPool: BufferPool
    private lateinit var chain: ChainedWriteBuffer
    private lateinit var scratch: GrowingScratch

    @Setup
    fun setup() {
        source = BufferFactory.Default.allocate(size.bytes)
        while (source.hasRemaining()) source.writeLong(source.position().toLong() * 0x9E3779B97F4A7C15uL.toLong())
        pool = BufferPool(maxPoolSize = 32, defaultBufferSize = piece.bytes)
        linkPool = BufferPool(maxPoolSize = 8192, defaultBufferSize = link.bytes)
        chain = ChainedWriteBuffer(linkPool)
        scratch = GrowingScratch(pool, piece)
    }

    @TearDown
    fun tearDown() {
        chain.release()
        pool.trim()
        linkPool.trim()
    }

    private inline fun stream(emit: (Int) -> Unit) {
        var at = 0
        while (at < size) {
            val n = minOf(piece, size - at)
            source.position(at)
            source.setLimit(at + n)
            emit(n)
            at += n
        }
        source.setLimit(size)
    }

    @Benchmark
    fun copy(): Int {
        scratch.reset(piece)
        stream { n -> scratch.ensure(n).write(source) }
        val s = scratch.buffer
        val length = s.position()
        val dest = pool.acquire((4 + length).bytes)
        dest.writeVariableByteInteger(length)
        s.resetForRead()
        dest.write(s)
        val written = dest.position()
        pool.release(dest)
        return written
    }

    @Benchmark
    fun exact(): Int {
        val dest = pool.acquire((4 + size).bytes)
        dest.writeVariableByteInteger(size)
        stream { _ -> dest.write(source) }
        val written = dest.position()
        pool.release(dest)
        return written
    }

    @Benchmark
    fun chain(): Int {
        val slot = chain.reserve(4)
        stream { _ -> chain.write(source) }
        val length = chain.bytesAfter(slot)
        chain.settle(slot, variableByteSizeInt(length)) { it.writeVariableByteInteger(length) }
        return chain.drain()
    }
}

/**
 * Case 4 / M6: frames nested [depth] deep, each a QUIC-varint type and length around the next,
 * innermost a body of [body] bytes (HTTP/3 DATA inside a STREAM frame at depth 2).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class ChainNestedBenchmark {
    @Param("20", "200", "2048", "16384")
    var body = 0

    @Param("1", "3", "8")
    var depth = 0

    private lateinit var source: PlatformBuffer
    private lateinit var pool: BufferPool
    private lateinit var closing: ChainedWriteBuffer
    private lateinit var splitting: ChainedWriteBuffer
    private val sizes = IntArray(9)
    private lateinit var recursiveTarget: PlatformBuffer

    @Setup
    fun setup() {
        source = BufferFactory.Default.allocate(body.bytes).also { b -> repeat(body) { b.writeByte(it.toByte()) } }
        recursiveTarget = BufferFactory.Default.allocate((body + 9 * 9).bytes)
        pool = BufferPool(maxPoolSize = 256, defaultBufferSize = 16384.bytes)
        closing = ChainedWriteBuffer(pool).also { it.gapCloseLimit = Int.MAX_VALUE }
        splitting = ChainedWriteBuffer(pool).also { it.gapCloseLimit = 0 }
    }

    @TearDown
    fun tearDown() {
        closing.release()
        splitting.release()
        pool.trim()
    }

    /** Each level encoded into its own scratch, then copied whole into the level outside it. */
    @Benchmark
    fun copy(): Int {
        var inner = pool.acquire(body.bytes)
        source.position(0)
        inner.write(source)
        for (level in 0 until depth) {
            val length = inner.position().toLong()
            val outer = pool.acquire((1 + quicVarintSize(length) + length.toInt()).bytes)
            outer.writeByte(level.toByte())
            outer.writeQuicVarint(length)
            inner.resetForRead()
            outer.write(inner)
            pool.release(inner)
            inner = outer
        }
        val written = inner.position()
        pool.release(inner)
        return written
    }

    @Benchmark
    fun exact(): Int {
        var length = body
        for (level in depth - 1 downTo 0) {
            sizes[level] = length
            length += 1 + quicVarintSize(length.toLong())
        }
        val dest = pool.acquire(length.bytes)
        for (level in 0 until depth) {
            dest.writeByte((depth - 1 - level).toByte())
            dest.writeQuicVarint(sizes[level].toLong())
        }
        source.position(0)
        dest.write(source)
        val written = dest.position()
        pool.release(dest)
        return written
    }

    /**
     * Size-first as a codec does it when the sizes are not arithmetic: one recursive pass sizes
     * each level (inner first), a second recursive pass writes. `exact` above is the floor no
     * codec over a real message tree reaches: its sizes come from a flat loop over known numbers.
     */
    @Benchmark
    fun exactRecursive(): Int {
        val size = sizeLevel(depth)
        val dest = recursiveTarget
        dest.resetForWrite()
        dest.setLimit(size)
        writeLevel(depth)
        return dest.position()
    }

    private fun sizeLevel(level: Int): Int {
        if (level == 0) return source.limit()
        val inner = sizeLevel(level - 1)
        sizes[level - 1] = inner
        return 1 + quicVarintSize(inner.toLong()) + inner
    }

    // Writes into recursiveTarget, a field: a pooled buffer passed down the recursion escapes and its
    // wrapper is allocated per op (72 B), a cost no part of the comparison is about.
    private fun writeLevel(level: Int) {
        val dest = recursiveTarget
        if (level == 0) {
            source.position(0)
            dest.write(source)
            return
        }
        dest.writeByte((level - 1).toByte())
        dest.writeQuicVarint(sizes[level - 1].toLong())
        writeLevel(level - 1)
    }

    private fun nested(chain: ChainedWriteBuffer): Int {
        encodeLevel(chain, depth)
        return chain.drain()
    }

    private fun encodeLevel(
        chain: ChainedWriteBuffer,
        level: Int,
    ) {
        if (level == 0) {
            source.position(0)
            chain.write(source)
            return
        }
        val slot = chain.reserve(9)
        encodeLevel(chain, level - 1)
        val length = chain.bytesAfter(slot).toLong()
        chain.settle(slot, 1 + quicVarintSize(length)) {
            it.writeByte((level - 1).toByte())
            it.writeQuicVarint(length)
        }
    }

    @Benchmark
    fun chainGapClose(): Int = nested(closing)

    @Benchmark
    fun chainSplit(): Int = nested(splitting)
}

/** Link counts per case, printed once so the report carries them next to the timings. */
object ChainLinkCounts {
    @JvmStatic
    fun main(args: Array<String>) {
        val report = StringBuilder()

        fun count(
            label: String,
            linkSize: Int,
            block: (ChainedWriteBuffer) -> Unit,
        ) {
            val pool = BufferPool(maxPoolSize = 8192, defaultBufferSize = linkSize.bytes)
            val chain = ChainedWriteBuffer(pool)
            block(chain)
            report.append("$label link=$linkSize links=${chain.seal().links()} bytes=${chain.position()}\n")
            chain.release()
        }
        for (payload in listOf(64, 512)) {
            count("mqtt payload=$payload", 8192) { c ->
                val s = c.reserve(5)
                c.writeShort(38)
                c.writeText("sensors/building-7/floor-3/temperature")
                repeat(payload) { c.writeByte(1) }
                val n = c.bytesAfter(s)
                c.settle(s, 1 + variableByteSizeInt(n)) {
                    it.writeByte(0x30)
                    it.writeVariableByteInteger(n)
                }
            }
        }
        for (unit in listOf("abc", "äöü", "漢字か", "😀")) {
            for (chars in listOf(1024, 1 shl 20)) {
                count("text '$unit' chars=$chars", 16384) { c ->
                    val text = unit.repeat(chars / unit.length)
                    val s = c.reserve(4)
                    c.writeText(text)
                    val n = c.bytesAfter(s)
                    c.settle(s, variableByteSizeInt(n)) { it.writeVariableByteInteger(n) }
                }
            }
        }
        for (size in listOf(4 shl 20, 32 shl 20)) {
            for (link in listOf(8192, 16384, 65536)) {
                count("large size=$size", link) { c ->
                    val piece = BufferFactory.Default.allocate(65536.bytes)
                    val s = c.reserve(4)
                    repeat(size / 65536) {
                        piece.position(0)
                        c.write(piece)
                    }
                    val n = c.bytesAfter(s)
                    c.settle(s, variableByteSizeInt(n)) { it.writeVariableByteInteger(n) }
                }
            }
        }
        for (depth in listOf(1, 3, 8)) {
            for (body in listOf(20, 200, 2048, 16384)) {
                for (limit in listOf(Int.MAX_VALUE, 0)) {
                    count("nested depth=$depth body=$body ${if (limit == 0) "split" else "gapClose"}", 16384) { c ->
                        c.gapCloseLimit = limit

                        fun level(l: Int) {
                            if (l == 0) {
                                repeat(body) { c.writeByte(1) }
                                return
                            }
                            val s = c.reserve(9)
                            level(l - 1)
                            val n = c.bytesAfter(s).toLong()
                            c.settle(s, 1 + quicVarintSize(n)) {
                                it.writeByte(0)
                                it.writeQuicVarint(n)
                            }
                        }
                        level(depth)
                    }
                }
            }
        }
        print(report)
    }
}
