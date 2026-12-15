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
 * One framed message (a 4-byte length and its body) appended to a processor of the io pool in pieces and read whole.
 * Param `message:piece`: `64:64`, `1024:1024` and `65536:65536` arrive in one piece; `131072:65536` splits across two
 * large chunks; `4096:1` to `4096:4096` arrive in small pieces; `8192:4096` has a 4 KiB piece that joins a held one.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
open class StreamSmallPiecesBenchmark {
    @Param("64:64", "1024:1024", "65536:65536", "131072:65536", "4096:1", "4096:16", "4096:512", "4096:4096", "8192:4096")
    var shape: String = ""

    private lateinit var pieces: List<ReadBuffer>
    private lateinit var stream: StreamProcessor

    @Setup
    fun setup() {
        val (message, piece) = shape.split(":").map { it.toInt() }
        val all = ByteArray(message)
        val body = message - Int.SIZE_BYTES
        all[0] = (body ushr 24).toByte()
        all[1] = (body ushr 16).toByte()
        all[2] = (body ushr 8).toByte()
        all[3] = body.toByte()
        pieces =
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
        for (piece in pieces) {
            piece.position(0)
            stream.append(piece)
        }
        val length = stream.peekInt()
        stream.skip(Int.SIZE_BYTES)
        return stream.readBufferScoped(length) { remaining() }
    }
}
