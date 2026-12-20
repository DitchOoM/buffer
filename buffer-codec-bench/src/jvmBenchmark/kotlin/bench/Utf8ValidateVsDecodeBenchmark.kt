package bench

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.Utf8Progress
import com.ditchoom.buffer.Utf8Window
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.toNativeData
import com.ditchoom.buffer.writeBytes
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
 * Is validating UTF-8 the same cost as decoding it? The same bytes, on a direct and a heap buffer:
 * `readText(Strict)` (decode, which validates in the same pass), the JDK's `String(bytes, UTF_8)`,
 * and `Utf8Window.firstMalformedOffset` (validate only, no String). The validator takes a ByteArray,
 * so on a direct buffer it needs a staging copy; `stageOnly` is that copy alone, to subtract.
 */
@OptIn(InternalBufferApi::class)
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
open class Utf8ValidateVsDecodeBenchmark {
    @Param("ASCII", "MIXED10", "CJK")
    var content: String = ""

    @Param("64", "1024", "65536", "1048576")
    var size: Int = 0

    private lateinit var heapArray: ByteArray
    private lateinit var scratch: ByteArray
    private lateinit var direct: PlatformBuffer
    private lateinit var heap: PlatformBuffer
    private var len = 0

    @Setup
    fun setup() {
        val unit = "{\"id\":12345,\"name\":\"sensors/building-7/floor-3\",\"tags\":[\"a\",\"bb\",\"ccc\"],\"on\":true},"
        val cjkUnit = "{\"id\":12345,\"名称\":\"传感器/七号楼/三层/十二号房间/温度\",\"备注\":\"日本語のテキスト\"},"
        val text = StringBuilder()
        var i = 0
        when (content) {
            "ASCII" -> while (text.length < size) text.append(unit)
            // ~10% of chars replaced by 2-byte (accent) and 3-byte (CJK) chars, alternating.
            "MIXED10" ->
                while (text.length < size) {
                    for (c in unit) {
                        text.append(if (i++ % 10 == 5) (if ((i / 10) % 2 == 0) 'é' else '日') else c)
                    }
                }
            else -> while (text.length < size) text.append(cjkUnit)
        }
        var bytes = text.toString().encodeToByteArray()
        // Cut to exactly `size` on a character boundary; pad the remainder with spaces.
        var cut = minOf(size, bytes.size)
        while (cut > 0 && cut < bytes.size && (bytes[cut].toInt() and 0xC0) == 0x80) cut--
        bytes = bytes.copyOf(size).also { for (k in cut until size) it[k] = ' '.code.toByte() }
        heapArray = bytes
        len = size
        scratch = ByteArray(len)
        direct = BufferFactory.Default.allocate(len.bytes).apply { writeBytes(bytes); resetForRead() }
        heap = BufferFactory.managed().allocate(len.bytes).apply { writeBytes(bytes); resetForRead() }
        check(Utf8Window.firstMalformedOffset(bytes, 0, len) == Utf8Window.WELL_FORMED && Utf8Window.firstMalformedOffset(direct, 0, len) == Utf8Window.WELL_FORMED) { "input not well-formed" }
        val nonAscii = bytes.count { it < 0 }
        System.err.println("Utf8ValidateVsDecode $content/$size: $len B, ${100 * nonAscii / len}% non-ASCII bytes, direct=${direct::class.simpleName}")
    }


    /** The new validator straight over the direct buffer: no staging copy. */
    @Benchmark
    fun validateBufDirect(): Int = Utf8Window.firstMalformedOffset(direct, 0, len)

    /** The new validator over the heap buffer. */
    @Benchmark
    fun validateBufHeap(): Int = Utf8Window.firstMalformedOffset(heap, 0, len)

    /** The incremental form, four chunks cut on arbitrary bytes, state carried across the cuts. */
    @Benchmark
    fun validateChunkedDirect(): Int {
        var state: Utf8Progress.Valid = Utf8Progress.Valid.Start
        val step = (len + 3) / 4
        var at = 0
        while (at < len) {
            val n = minOf(step, len - at)
            when (val r = Utf8Window.validate(direct, at, n, state)) {
                is Utf8Progress.Valid -> state = r
                is Utf8Progress.Malformed -> return r.at
            }
            at += n
        }
        return if (state.isBoundary) -1 else len
    }

    @Benchmark
    fun decodeBufferDirect(): String = direct.also { it.position(0) }.readText(len, Utf8.Strict)

    @Benchmark
    fun decodeBufferHeap(): String = heap.also { it.position(0) }.readText(len, Utf8.Strict)

    /** JDK decode straight from a heap array (the heap buffer's own bytes). */
    @Benchmark
    fun decodeJdkHeap(): String = String(heapArray, 0, len, Charsets.UTF_8)

    /** Validate straight off the heap array: no copy, no String. */
    @Benchmark
    fun validateHeap(): Int = Utf8Window.firstMalformedOffset(heapArray, 0, len)

    /** Validate a direct buffer: bulk copy to a reused array, then the validator. */
    @Benchmark
    fun validateDirect(): Int {
        direct.toNativeData().byteBuffer.get(0, scratch, 0, len)
        return Utf8Window.firstMalformedOffset(scratch, 0, len)
    }

    /** The staging copy alone: what validateDirect pays before it validates. */
    @Benchmark
    fun stageOnly(): Int {
        direct.toNativeData().byteBuffer.get(0, scratch, 0, len)
        return scratch[0].toInt()
    }

    /** Direct decode by the JDK's route: bulk copy to a reused array, then String(bytes, UTF_8). */
    @Benchmark
    fun decodeJdkStagedDirect(): String {
        direct.toNativeData().byteBuffer.get(0, scratch, 0, len)
        return String(scratch, 0, len, Charsets.UTF_8)
    }
}
