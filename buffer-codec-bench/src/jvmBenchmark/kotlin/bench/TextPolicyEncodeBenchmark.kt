package bench

import bench.json.Note
import bench.json.PlainBatch
import bench.json.PlainNote
import bench.json.SealedBatch
import bench.json.noteTexts
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.kotlinx.codec
import com.ditchoom.buffer.kotlinxio.asRawSink
import kotlinx.io.buffered
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.io.encodeToSink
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
 * KotlinxCodec.encode of a ~65 KB document with many strings, against a bare `encodeToSink` of the
 * same value: the codec's check is the difference. `sealed*` is the pre-pass route (strings scanned
 * once by the check and once by kotlinx's transcoding), `plain*` the wrapper route.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class TextPolicyEncodeBenchmark {
    @Param("ASCII", "CJK")
    var text: String = ""

    private val json = Json
    private val sealedCodec = json.codec<SealedBatch>()
    private val plainCodec = json.codec<PlainBatch>()
    private lateinit var sealed: SealedBatch
    private lateinit var plain: PlainBatch
    private lateinit var output: PlatformBuffer

    @Setup
    fun setup() {
        val per = if (text == "ASCII") 100 else 150
        val notes = noteTexts(65_000 / per, text == "CJK")
        sealed = SealedBatch(notes.map { Note(it.first, it.second) })
        plain = PlainBatch(notes.map { PlainNote(it.first, it.second) })
        output = BufferFactory.Default.allocate((1 shl 20).bytes)
        System.err.println("TextPolicyEncodeBenchmark $text: ${json.encodeToString(SealedBatch.serializer(), sealed).encodeToByteArray().size} B")
    }

    private fun cleared(): PlatformBuffer = output.also { it.resetForWrite() }

    @Benchmark
    fun sealedCodec(): Int = cleared().also { sealedCodec.encode(it, sealed, EncodeContext.Empty) }.position()

    @Benchmark
    fun sealedBareSink(): Int =
        cleared().also {
            val sink = it.asRawSink().buffered()
            json.encodeToSink(SealedBatch.serializer(), sealed, sink)
            sink.flush()
        }.position()

    @Benchmark
    fun plainCodec(): Int = cleared().also { plainCodec.encode(it, plain, EncodeContext.Empty) }.position()

    @Benchmark
    fun plainBareSink(): Int =
        cleared().also {
            val sink = it.asRawSink().buffered()
            json.encodeToSink(PlainBatch.serializer(), plain, sink)
            sink.flush()
        }.position()
}
