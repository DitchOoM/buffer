package bench

import bench.encode.TextEncoder
import bench.encode.asciiText
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.encodeOwned
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.codec.encodeToSegments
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

/** One value encoded into links and walked as a gather write would: encodeToSegments + forEachRun (B2). */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(3)
open class EncodeGatherBenchmark {
    @Param("64", "512", "1024", "4096", "16384", "65536", "1048576")
    var bytes: Int = 0

    private lateinit var encoder: TextEncoder
    private lateinit var owned: OwnedText

    @Setup
    fun setup() {
        encoder = TextEncoder(asciiText(bytes))
        owned = OwnedText(asciiText(bytes))
    }

    @Benchmark
    fun encodeAndGather(): Int {
        val segments = encoder.encodeToSegments(Unit)
        var sum = 0
        segments.forEachRun { sum += it.remaining() }
        segments.close()
        return sum
    }

    /** The held path: encodeOwned (which compacts a small value in B2), walked as a gather write would, then closed. */
    @Benchmark
    fun encodeOwnedAndGather(): Int {
        val encoded = owned.encodeOwned(Unit)
        var sum = 0
        encoded.forEachLink { sum += it.remaining() }
        encoded.close()
        return sum
    }
}

/** An exact-size text codec, for [encodeOwned]. */
class OwnedText(
    private val text: String,
) : Codec<Unit> {
    override val wireSize: WireSize = WireSize.exact(text.length.bytes)

    override fun wireSize(
        value: Unit,
        context: EncodeContext,
    ): WireSize = wireSize

    override fun encode(
        buffer: WriteBuffer,
        value: Unit,
        context: EncodeContext,
    ) {
        buffer.writeText(text)
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ) = Unit
}
