package com.ditchoom.buffer.codec.test.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.LengthPrefixedListEncoder
import com.ditchoom.buffer.nativeMemoryAccess
import com.ditchoom.buffer.writeString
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
 * Text written through the codec's growable scratch buffer, the path of every length-prefixed or framed string
 * (MQTT 5 properties). `room*` rows reuse one scratch buffer that always has room, so they time the text write;
 * `grow*` rows take the encoder's defaults: a fresh 256-byte buffer, which a medium text outgrows.
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
@Suppress("TooManyFunctions") // one method per corpus, size and path
open class GrowableTextBenchmark {
    private lateinit var target: PlatformBuffer
    private lateinit var room: BufferFactory
    private val asciiSmall = listOf("topic/a1".repeat(SMALL / 8))
    private val asciiMedium = listOf("topic/a1".repeat(MEDIUM / 8))
    private val cjkSmall = listOf("é世ü界".repeat(SMALL / 4))
    private val cjkMedium = listOf("é世ü界".repeat(MEDIUM / 4))

    @Setup
    fun setup() {
        target = BufferFactory.Default.allocate(CAPACITY.bytes)
        room = Reuse(BufferFactory.Default.allocate(CAPACITY.bytes))
    }

    /** Hands out the same buffer every time. */
    private class Reuse(
        private val buffer: PlatformBuffer,
    ) : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = buffer.nativeMemoryAccess != null

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            buffer.resetForWrite()
            return buffer
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = BufferFactory.Default.wrap(array, byteOrder)
    }

    private object IntPrefix : Encoder<UInt> {
        override fun encode(
            buffer: WriteBuffer,
            value: UInt,
            context: EncodeContext,
        ) {
            buffer.writeInt(value.toInt())
        }
    }

    private object Text : Encoder<String> {
        override fun encode(
            buffer: WriteBuffer,
            value: String,
            context: EncodeContext,
        ) {
            buffer.writeText(value)
        }
    }

    private object Str : Encoder<String> {
        override fun encode(
            buffer: WriteBuffer,
            value: String,
            context: EncodeContext,
        ) {
            buffer.writeString(value)
        }
    }

    private fun encode(
        factory: BufferFactory,
        text: List<String>,
        element: Encoder<String>,
    ): Int {
        target.resetForWrite()
        LengthPrefixedListEncoder.encode(target, factory, IntPrefix, text, element, EncodeContext.Empty)
        return target.position()
    }

    @Benchmark fun roomTextAsciiSmall(): Int = encode(room, asciiSmall, Text)

    @Benchmark fun roomTextAsciiMedium(): Int = encode(room, asciiMedium, Text)

    @Benchmark fun roomTextCjkSmall(): Int = encode(room, cjkSmall, Text)

    @Benchmark fun roomTextCjkMedium(): Int = encode(room, cjkMedium, Text)

    @Benchmark fun roomStringAsciiSmall(): Int = encode(room, asciiSmall, Str)

    @Benchmark fun roomStringAsciiMedium(): Int = encode(room, asciiMedium, Str)

    @Benchmark fun roomStringCjkSmall(): Int = encode(room, cjkSmall, Str)

    @Benchmark fun roomStringCjkMedium(): Int = encode(room, cjkMedium, Str)

    @Benchmark fun growTextAsciiSmall(): Int = encode(BufferFactory.Default, asciiSmall, Text)

    @Benchmark fun growTextAsciiMedium(): Int = encode(BufferFactory.Default, asciiMedium, Text)

    @Benchmark fun growTextCjkSmall(): Int = encode(BufferFactory.Default, cjkSmall, Text)

    @Benchmark fun growTextCjkMedium(): Int = encode(BufferFactory.Default, cjkMedium, Text)

    @Benchmark fun growStringAsciiSmall(): Int = encode(BufferFactory.Default, asciiSmall, Str)

    @Benchmark fun growStringAsciiMedium(): Int = encode(BufferFactory.Default, asciiMedium, Str)

    @Benchmark fun growStringCjkSmall(): Int = encode(BufferFactory.Default, cjkSmall, Str)

    @Benchmark fun growStringCjkMedium(): Int = encode(BufferFactory.Default, cjkMedium, Str)

    private companion object {
        const val SMALL = 64
        const val MEDIUM = 1024
        const val CAPACITY = 8192
    }
}
