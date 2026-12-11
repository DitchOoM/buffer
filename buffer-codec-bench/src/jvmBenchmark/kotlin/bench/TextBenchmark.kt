package bench

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readBytes
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.toNativeData
import com.ditchoom.buffer.writeBytes
import com.ditchoom.buffer.writeText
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
 * The per-field string cost every codec pays: decode [bytes] UTF-8 bytes into a String (and encode
 * back) on a direct (Default) vs heap (managed) buffer, through buffer's readText/writeText vs the
 * JDK's String(byte[], UTF_8) after a staging copy.
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class TextBenchmark {
    @Param("ASCII", "CJK")
    var text: String = ""

    @Param("46", "512")
    var bytes: Int = 0

    private lateinit var s: String
    private lateinit var direct: PlatformBuffer
    private lateinit var heap: PlatformBuffer
    private lateinit var out: PlatformBuffer
    private lateinit var scratch: ByteArray
    private var len = 0

    @Setup
    fun setup() {
        val unit = if (text == "ASCII") "sensors/building-7/floor-3/room-12/temperature" else "传感器/七号楼/三层/十二号房间/温度"
        val sb = StringBuilder()
        while (sb.toString().encodeToByteArray().size < bytes) sb.append(unit)
        var str = sb.toString()
        while (str.encodeToByteArray().size > bytes) str = str.dropLast(1)
        s = str
        val enc = s.encodeToByteArray()
        len = enc.size
        direct = BufferFactory.Default.allocate(len.bytes).apply { writeBytes(enc); resetForRead() }
        heap = BufferFactory.managed().allocate(len.bytes).apply { writeBytes(enc); resetForRead() }
        out = BufferFactory.Default.allocate((len * 2).bytes)
        scratch = ByteArray(len)
        System.err.println("TextBenchmark $text/$bytes: ${s.length} chars, $len B, direct=${direct::class.simpleName}")
    }

    @Benchmark
    fun readTextStrictDirect(): String = direct.also { it.position(0) }.readText(len, Utf8.Strict)

    @Benchmark
    fun readTextStrictHeap(): String = heap.also { it.position(0) }.readText(len, Utf8.Strict)

    /** Alternative for direct memory: one bulk copy into a reused array, then the JDK's String decode. */
    @Benchmark
    fun stagedJdkStringDirect(): String {
        val bb = direct.also { it.position(0) }.toNativeData().byteBuffer
        bb.get(scratch, 0, len)
        return String(scratch, 0, len, Charsets.UTF_8)
    }

    /** The zero-copy payload view a codec hands out: a 16-byte slice of the input. */
    @Benchmark
    fun slice16Direct(): Any = direct.also { it.position(0) }.readBytes(16)

    @Benchmark
    fun slice16Heap(): Any = heap.also { it.position(0) }.readBytes(16)

    /** The copy alternative: 16 bytes into a fresh array. */
    @Benchmark
    fun copy16Direct(): ByteArray = direct.also { it.position(0) }.readByteArray(16)

    @Benchmark
    fun writeTextStrictDirect(): Int = out.also { it.resetForWrite() }.writeText(s, Utf8.Strict).position()

    @Benchmark
    fun writeTextLenientDirect(): Int = out.also { it.resetForWrite() }.writeText(s, Utf8.Lenient).position()
}
