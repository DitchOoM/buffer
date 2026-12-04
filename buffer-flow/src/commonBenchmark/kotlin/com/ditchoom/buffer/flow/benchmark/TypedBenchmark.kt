package com.ditchoom.buffer.flow.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import com.ditchoom.buffer.flow.ByteSink
import com.ditchoom.buffer.flow.ByteSource
import com.ditchoom.buffer.flow.BytesWritten
import com.ditchoom.buffer.flow.ReadPolicy
import com.ditchoom.buffer.flow.ReadResult
import com.ditchoom.buffer.flow.WritePolicy
import com.ditchoom.buffer.flow.typed
import com.ditchoom.buffer.stream.StreamProcessor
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
import kotlinx.coroutines.runBlocking
import kotlin.time.Duration

/**
 * The typed bridge: [typed] send (encode + write per message) and receive (frame + decode per
 * message), [MESSAGES] messages per operation, for a fixed-size ([LongFrame], `Exact`) and a
 * variable-size ([TextFrame], `BackPatch`) codec.
 */
@Suppress("MagicNumber") // wire layouts of the two fixture codecs
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
open class TypedBenchmark {
    private lateinit var longWire: PlatformBuffer
    private lateinit var textWire: PlatformBuffer
    private lateinit var text: String

    @Setup
    fun setup() {
        text = "x".repeat(TEXT_CHARS)
        longWire = wire(LongFrame, List(MESSAGES) { it.toLong() })
        textWire = wire(TextFrame, List(MESSAGES) { text })
    }

    @Benchmark
    fun sendExact(): Int =
        runBlocking {
            val sink = DiscardingSink()
            val sender = sink.typed(LongFrame)
            for (i in 0 until MESSAGES) sender.send(i.toLong())
            sink.bytes
        }

    @Benchmark
    fun sendBackPatch(): Int =
        runBlocking {
            val sink = DiscardingSink()
            val sender = sink.typed(TextFrame)
            for (i in 0 until MESSAGES) sender.send(text)
            sink.bytes
        }

    @Benchmark
    fun receiveExact(): Long =
        runBlocking {
            var sum = 0L
            OneChunkSource(longWire).typed(LongFrame).receiveEach { sum += it }
            sum
        }

    @Benchmark
    fun receiveBackPatch(): Int =
        runBlocking {
            var chars = 0
            OneChunkSource(textWire).typed(TextFrame).receiveEach { chars += it.length }
            chars
        }

    private fun <T> wire(
        codec: Codec<T>,
        values: List<T>,
    ): PlatformBuffer {
        val out = BufferFactory.Default.allocate(values.size * (TEXT_CHARS + 16))
        for (v in values) {
            val one = codec.encodeToPlatformBuffer(v)
            out.write(one)
            one.freeNativeMemory()
        }
        out.resetForRead()
        return out
    }

    /** A sink that takes every byte and keeps none. */
    private class DiscardingSink : ByteSink {
        var bytes = 0
        override val isOpen: Boolean get() = true
        override val writePolicy: WritePolicy get() = WritePolicy.UntilClosed

        override suspend fun write(
            buffer: ReadBuffer,
            deadline: Duration,
        ): BytesWritten {
            val n = buffer.remaining()
            buffer.position(buffer.limit())
            bytes += n
            return BytesWritten(n)
        }
    }

    /** One read hands over a view of [wire]; the next one is the peer's FIN. */
    private class OneChunkSource(
        private val wire: PlatformBuffer,
    ) : ByteSource {
        private var delivered = false
        override val isOpen: Boolean get() = !delivered
        override val readPolicy: ReadPolicy get() = ReadPolicy.UntilClosed

        override suspend fun read(deadline: Duration): ReadResult {
            if (delivered) return ReadResult.End.PeerFinished
            delivered = true
            return ReadResult.Data(wire.slice())
        }
    }

    /** `[0x08][Long]`: an `Exact(9)` frame. */
    object LongFrame : Codec<Long> {
        override fun encode(
            buffer: WriteBuffer,
            value: Long,
            context: EncodeContext,
        ) {
            buffer.writeByte(8)
            buffer.writeLong(value)
        }

        override fun wireSize(
            value: Long,
            context: EncodeContext,
        ): WireSize = WireSize.Exact(9)

        override fun decode(
            buffer: ReadBuffer,
            context: DecodeContext,
        ): Long {
            buffer.readByte()
            return buffer.readLong()
        }

        override fun peekFrameSize(
            stream: StreamProcessor,
            baseOffset: Int,
        ): PeekResult = if (stream.available() - baseOffset >= 9) PeekResult.Complete(9) else PeekResult.NeedsMoreData
    }

    /** `[u16 length][UTF-8]`: a `BackPatch` frame. */
    object TextFrame : Codec<String> {
        override fun encode(
            buffer: WriteBuffer,
            value: String,
            context: EncodeContext,
        ) {
            val start = buffer.position()
            buffer.writeShort(0)
            buffer.writeString(value, Charset.UTF8)
            val end = buffer.position()
            buffer.position(start)
            buffer.writeShort((end - start - 2).toShort())
            buffer.position(end)
        }

        override fun decode(
            buffer: ReadBuffer,
            context: DecodeContext,
        ): String = buffer.readString(buffer.readShort().toInt() and 0xFFFF, Charset.UTF8)

        override fun peekFrameSize(
            stream: StreamProcessor,
            baseOffset: Int,
        ): PeekResult {
            if (stream.available() - baseOffset < 2) return PeekResult.NeedsMoreData
            val total = 2 + (stream.peekShort(baseOffset).toInt() and 0xFFFF)
            val whole = stream.available() - baseOffset >= total
            return if (whole) PeekResult.Complete(total) else PeekResult.NeedsMoreData
        }
    }

    private companion object {
        const val MESSAGES = 64
        const val TEXT_CHARS = 48
    }
}
