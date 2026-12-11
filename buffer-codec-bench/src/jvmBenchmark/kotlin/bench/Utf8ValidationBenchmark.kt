package bench

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Utf8Window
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
 * What KotlinxCodec's decode pays to validate a 65 KB document: it copies the document in 8 KiB
 * segments and validates each with [Utf8Window.firstMalformedOffset] while the segment is in cache.
 * `copyOnly` is the no-validation baseline; the difference is the validator's cost.
 */
@OptIn(InternalBufferApi::class)
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class Utf8ValidationBenchmark {
    @Param("ASCII_HEAVY", "MULTIBYTE_HEAVY")
    var text: String = ""

    private lateinit var document: ByteArray
    private val segment = ByteArray(SEGMENT)

    @Setup
    fun setup() {
        val unit =
            if (text == "ASCII_HEAVY") {
                "{\"id\":12345,\"name\":\"sensors/building-7/floor-3\",\"note\":\"café\",\"tags\":[\"a\",\"bb\",\"ccc\"]},"
            } else {
                "{\"id\":12345,\"name\":\"传感器/七号楼/三层/十二号房间/温度\",\"note\":\"日本語のテキスト\"},"
            }
        val sb = StringBuilder()
        while (sb.length * 2 < DOCUMENT_BYTES) sb.append(unit)
        document = sb.toString().encodeToByteArray().copyOf(DOCUMENT_BYTES).also { trimToBoundary(it) }
        System.err.println("Utf8ValidationBenchmark $text: ${document.size} B")
    }

    private fun trimToBoundary(bytes: ByteArray) {
        // The cut may split a sequence; blank the tail of continuation bytes and their lead.
        var i = bytes.size - 1
        while (i >= 0 && (bytes[i].toInt() and 0xC0) == 0x80) bytes[i--] = ' '.code.toByte()
        if (i >= 0 && bytes[i].toInt() and 0x80 != 0) bytes[i] = ' '.code.toByte()
    }

    @Benchmark
    fun copyOnly(): Int {
        var sum = 0
        var from = 0
        while (from < document.size) {
            val n = minOf(SEGMENT, document.size - from)
            System.arraycopy(document, from, segment, 0, n)
            sum += segment[0]
            from += n
        }
        return sum
    }

    @Benchmark
    fun copyAndValidate(): Int {
        var sum = 0
        var from = 0
        while (from < document.size) {
            val n = minOf(SEGMENT, document.size - from)
            System.arraycopy(document, from, segment, 0, n)
            sum += Utf8Window.firstMalformedOffset(segment, 0, n)
            from += n
        }
        return sum
    }

    private companion object {
        const val SEGMENT = 8192
        const val DOCUMENT_BYTES = 65_536
    }
}
