package bench

import bench.encode.TextEncoder
import bench.encode.asciiText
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
    @Param("64", "1024", "65536", "1048576")
    var bytes: Int = 0

    private lateinit var encoder: TextEncoder

    @Setup
    fun setup() {
        encoder = TextEncoder(asciiText(bytes))
    }

    @Benchmark
    fun encodeAndGather(): Int {
        val segments = encoder.encodeToSegments(Unit)
        var sum = 0
        segments.forEachRun { sum += it.remaining() }
        segments.close()
        return sum
    }
}

