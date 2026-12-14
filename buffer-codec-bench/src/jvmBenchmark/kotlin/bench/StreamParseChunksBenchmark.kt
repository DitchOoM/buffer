package bench

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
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
 * StreamProcessor parse over chunks appended as ReadBuffers (the path that exists before and after B3): 16 frames of a
 * 4-byte length and 100 body bytes, cut into chunks of [chunkBytes]. 4096 keeps every frame inside one chunk; 48 makes
 * every frame straddle chunks. The chunk-only path must not regress against the commit before segments.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
open class StreamParseChunksBenchmark {
    @Param("4096", "48")
    var chunkBytes: Int = 0

    private lateinit var chunks: List<ReadBuffer>
    private lateinit var stream: StreamProcessor

    @Setup
    fun setup() {
        val frames = 16
        val body = 100
        val all = ByteArray(frames * (4 + body))
        var at = 0
        repeat(frames) {
            all[at + 3] = body.toByte()
            at += 4 + body
        }
        chunks =
            all.toList().chunked(chunkBytes).map { part ->
                val buffer = BufferFactory.Default.allocate(part.size.bytes)
                for (b in part) buffer.writeByte(b)
                buffer.resetForRead()
                buffer
            }
        stream = StreamProcessor.create(BufferPool(defaultBufferSize = 4096.bytes))
    }

    @Benchmark
    fun appendAndParse(): Int {
        for (chunk in chunks) {
            chunk.position(0)
            stream.append(chunk)
        }
        var sum = 0
        while (stream.available() >= Int.SIZE_BYTES) {
            val length = stream.peekInt()
            if (stream.available() < Int.SIZE_BYTES + length) break
            stream.skip(Int.SIZE_BYTES)
            sum += stream.readBufferScoped(length) { remaining() }
        }
        return sum
    }
}
