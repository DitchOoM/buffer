package bench

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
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
 * One framed message (a 4-byte length and its body) appended to a processor of the io pool in pieces and read whole.
 * Param `source:message:piece`: `exact` pieces are buffers of exactly their bytes; `pooled` pieces are 64 KiB runs of the
 * io pool, taken and filled for each message as a socket's reads are. `64:64`, `1024:1024` and `65536:65536` arrive in
 * one piece; `131072:65536` splits across two large chunks; the rest arrive in smaller pieces.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
open class StreamSmallPiecesBenchmark {
    @Param(
        "exact:64:64",
        "exact:1024:1024",
        "exact:65536:65536",
        "exact:131072:65536",
        "exact:4096:1",
        "exact:4096:16",
        "exact:4096:32",
        "exact:4096:64",
        "exact:4096:512",
        "exact:4096:1200",
        "exact:4096:1400",
        "exact:4096:4096",
        "exact:8192:4096",
        "pooled:64:64",
        "pooled:4096:1",
        "pooled:4096:16",
        "pooled:4096:512",
        "pooled:4096:1200",
        "pooled:4096:1400",
        "pooled:4096:4096",
    )
    var shape: String = ""

    private lateinit var templates: List<ReadBuffer>
    private lateinit var stream: StreamProcessor
    private var pooled = false

    @Setup
    fun setup() {
        val parts = shape.split(":")
        pooled = parts[0] == "pooled"
        val message = parts[1].toInt()
        val piece = parts[2].toInt()
        val all = ByteArray(message)
        val body = message - Int.SIZE_BYTES
        all[0] = (body ushr 24).toByte()
        all[1] = (body ushr 16).toByte()
        all[2] = (body ushr 8).toByte()
        all[3] = body.toByte()
        templates =
            all.toList().chunked(piece).map { part ->
                val buffer = BufferFactory.Default.allocate(part.size.bytes)
                for (b in part) buffer.writeByte(b)
                buffer.resetForRead()
                buffer
            }
        stream = StreamProcessor.create(BufferPool.io)
    }

    @Benchmark
    fun appendAndRead(): Int {
        for (i in templates.indices) {
            val template = templates[i]
            template.position(0)
            if (pooled) {
                val run = BufferPool.io.acquire(RUN.bytes) as PlatformBuffer
                run.write(template)
                run.resetForRead()
                stream.append(run)
            } else {
                stream.append(template)
            }
        }
        val length = stream.peekInt()
        stream.skip(Int.SIZE_BYTES)
        return stream.readBufferScoped(length) { remaining() }
    }

    private companion object {
        const val RUN = 64 * 1024
    }
}
