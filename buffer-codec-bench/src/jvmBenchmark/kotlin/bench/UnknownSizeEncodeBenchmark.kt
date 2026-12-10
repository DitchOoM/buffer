package bench

import bench.encode.TextEncoder
import bench.encode.asciiText
import bench.encode.encodeGrowingAndRetrying
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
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

/** Encoding an unknown-size value into one PlatformBuffer: grow-and-retry (old) against one encode into pooled links then one copy (new). */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 4, time = 1)
@Fork(1)
open class UnknownSizeEncodeBenchmark {
    @Param("64", "8192", "66560", "1048576")
    var bytes: Int = 0

    private lateinit var encoder: TextEncoder

    @Setup
    fun setup() {
        encoder = TextEncoder(asciiText(bytes))
    }

    @Benchmark
    fun oldGrowAndRetry(): Int = encoder.encodeGrowingAndRetrying().also { it.freeNativeMemory() }.limit()

    @Benchmark
    fun newChainThenExactCopy(): Int = encoder.encodeToPlatformBuffer(Unit).also { it.freeNativeMemory() }.limit()
}
