package bench

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.compression.CompressionAlgorithm
import com.ditchoom.buffer.compression.StreamingCompressor
import com.ditchoom.buffer.compression.create
import com.ditchoom.buffer.compression.decompress
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import com.ditchoom.buffer.stream.builder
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
 * StreamProcessor with `.decompress(...)`: one message of 16 KiB of text, raw deflate with a sync flush (so a
 * persistent decompressor takes the same message again and again), cut into compressed chunks of [chunkBytes] and
 * appended one by one, then drained. Measures the ingress through the decompression transform (before and after the
 * single-ingress change) and what the pool gives the output.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
open class StreamDecompressBenchmark {
    @Param("1024", "256")
    var chunkBytes: Int = 0

    private lateinit var chunks: List<ReadBuffer>
    private lateinit var limits: IntArray
    private lateinit var stream: StreamProcessor

    @Setup
    fun setup() {
        val plain = BufferFactory.Default.allocate(16384.bytes)
        var seed = 1
        repeat(16384) {
            seed = seed * 1103515245 + 12345
            plain.writeByte(('a' + ((seed ushr 16) and 7)).code.toByte())
        }
        plain.resetForRead()
        val compressor = StreamingCompressor.create(CompressionAlgorithm.Raw)
        val compressed = ArrayList<Byte>()
        compressor.compress(plain) { out -> while (out.hasRemaining()) compressed += out.readByte() }
        compressor.flush { out -> while (out.hasRemaining()) compressed += out.readByte() }
        compressor.close()
        chunks =
            compressed.chunked(chunkBytes).map { part ->
                val buffer = BufferFactory.Default.allocate(part.size.bytes)
                for (b in part) buffer.writeByte(b)
                buffer.resetForRead()
                buffer
            }
        limits = IntArray(chunks.size) { chunks[it].limit() }
        val pool = BufferPool(defaultBufferSize = 32768.bytes)
        stream = StreamProcessor.builder(pool).decompress(CompressionAlgorithm.Raw).build()
    }

    @TearDown
    fun tearDown() {
        stream.release()
    }

    @Benchmark
    fun appendAndDrain(): Int {
        for (at in chunks.indices) {
            val chunk = chunks[at]
            chunk.position(0)
            chunk.setLimit(limits[at])
            stream.append(chunk)
        }
        val n = stream.available()
        stream.skip(n)
        return n
    }
}
