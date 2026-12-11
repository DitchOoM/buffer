package bench

import bench.json.Customer
import bench.json.customer
import bench.json.decodeIo
import bench.json.decodeMoshi
import bench.json.decodeString
import bench.json.encodeIo
import bench.json.encodeMoshi
import bench.json.encodeString
import bench.mqtt.Text
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OperationsPerInvocation
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup
import org.openjdk.jmh.infra.Blackhole
import java.util.concurrent.TimeUnit

/** Case 3: N newline-delimited JSON Customer objects (~10 fields, nested object, arrays, text). */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class JsonBenchmark {
    @Param("ASCII", "CJK")
    var text: String = ""

    private lateinit var input: PlatformBuffer
    private lateinit var output: PlatformBuffer
    private lateinit var values: Array<Customer>
    private var len = 0

    @Setup
    fun setup() {
        val t = Text.valueOf(text)
        values = Array(N) { customer(it, t) }
        output = BufferFactory.Default.allocate((N * 1024).bytes)
        encodeString(values, output)
        len = output.position()
        output.resetForRead()
        input = BufferFactory.Default.allocate(len.bytes).apply { write(output); resetForRead() }
        System.err.println("JsonBenchmark $text: ${len / N} B/msg")
    }

    private fun rewind(): ReadBuffer = input.also { it.position(0); it.setLimit(len) }

    private fun clear(): PlatformBuffer = output.also { it.resetForWrite() }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeJsonIo(bh: Blackhole) = decodeIo(rewind()) { bh.consume(it) }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeKotlinxString(bh: Blackhole) = decodeString(rewind()) { bh.consume(it) }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeMoshi(bh: Blackhole) = decodeMoshi(rewind()) { bh.consume(it) }

    @Benchmark @OperationsPerInvocation(N)
    fun encodeJsonIo(): Int = clear().also { encodeIo(values, it) }.position()

    @Benchmark @OperationsPerInvocation(N)
    fun encodeKotlinxString(): Int = clear().also { encodeString(values, it) }.position()

    @Benchmark @OperationsPerInvocation(N)
    fun encodeMoshi(): Int = clear().also { encodeMoshi(values, it) }.position()
}
