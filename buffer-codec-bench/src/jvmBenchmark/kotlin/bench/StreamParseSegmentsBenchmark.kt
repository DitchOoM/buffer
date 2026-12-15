package bench

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunBytes
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.pool.segmentsRunTotal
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
 * The same 16 frames, sealed into runs of [runBytes] (the seal is in both sides): appended as owned segments (B3) against
 * the old way, each run handed in as a ReadBuffer that holds its run (appendRunsAsChunks, the default body).
 */
@OptIn(InternalBufferApi::class)
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
open class StreamParseSegmentsBenchmark {
    @Param("4096", "48")
    var runBytes: Int = 0

    private lateinit var chain: ChainedWriteBuffer
    private lateinit var stream: StreamProcessor

    @Setup
    fun setup() {
        chain = ChainedWriteBuffer(BufferPool(maxPoolSize = 64, defaultBufferSize = runBytes.bytes))
        stream = StreamProcessor.create(BufferPool(defaultBufferSize = 4096.bytes))
    }

    private fun sealFrames(): ByteSegments {
        repeat(16) {
            chain.writeInt(100)
            for (i in 0 until 100) chain.writeByte(i.toByte())
        }
        return byteSegmentsOf(chain.sealHandle())
    }

    private fun parse(): Int {
        var sum = 0
        while (stream.available() >= Int.SIZE_BYTES) {
            val length = stream.peekInt()
            if (stream.available() < Int.SIZE_BYTES + length) break
            stream.skip(Int.SIZE_BYTES)
            sum += stream.readBufferScoped(length) { remaining() }
        }
        return sum
    }

    /** The old way in: each run handed in as a ReadBuffer that holds its run, one chunk per run. */
    private fun appendRunsAsChunks(segments: ByteSegments) {
        val handle = handleOf(segments.giveAway())
        val runs = segmentsRunTotal(handle)
        try {
            var run = 0
            while (run < runs) {
                stream.append(segmentsRunSlice(handle, run, 0, segmentsRunBytes(handle, run)))
                run++
            }
        } finally {
            byteSegmentsOf(handle).close()
        }
    }

    @Benchmark
    fun segmentsOwned(): Int {
        stream.append(sealFrames())
        return parse()
    }

    @Benchmark
    fun runsAsChunks(): Int {
        appendRunsAsChunks(sealFrames())
        return parse()
    }
}
