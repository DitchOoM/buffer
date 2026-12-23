package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BaseJvmBuffer
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.TextOutcome
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.Utf8Check
import com.ditchoom.buffer.Utf8Checked
import com.ditchoom.buffer.Utf8TextDecoder
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeText
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Param
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.Warmup
import java.nio.ByteBuffer

/**
 * The standing text matrix: UTF-8 encode (lenient and strict), decode, and encoded size (lenient and
 * strict) over every content kind, length, buffer kind and JVM profile state. Its correctness twin is
 * `Utf8TextMatrixTests`. A change to text encode, decode or sizing is judged on every cell of this
 * matrix, not on the cell it targets: a fix that helps one and hurts another is a move of the problem.
 * Run it with `scripts/text-matrix.sh`, which also builds the base-versus-new summary.
 *
 * `profile = polluted` reads a UTF-16 string through `String.charAt` and formats a number before the
 * trial. `String.charAt` has one JVM-wide branch profile, and anything that touches it that way makes C2
 * keep its UTF-16 branch as a call inside every later per-char loop, Latin-1 text included. `fresh` is
 * the same JVM without that, which no real application is. `lone` text holds unpaired surrogates, so
 * its strict cells use the policy that reports them as data instead of throwing.
 *
 * Chars 255, 256 and 257 straddle a 256-char window; 1024 and above cross the 512-char one.
 *
 * `buffer = addressless` is a direct buffer whose address the library cannot resolve: what Android's direct
 * buffers, JDK 17-20 without `--add-opens`, and a fat jar without `Multi-Release` get.
 */
@State(Scope.Thread)
@Warmup(iterations = 60, time = 10, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 100, timeUnit = BenchmarkTimeUnit.MILLISECONDS)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(BenchmarkTimeUnit.NANOSECONDS)
open class Utf8TextMatrixBenchmark {
    @Param("ascii", "latin1", "cjk", "emoji", "mixedStart", "mixedMiddle", "mixedEnd", "lone")
    var content = ""

    @Param("0", "1", "7", "8", "15", "16", "27", "64", "255", "256", "257", "1024", "65536")
    var chars = 0

    @Param("heap", "native", "addressless")
    var buffer = ""

    @Param("fresh", "polluted")
    var profile = ""

    private lateinit var text: String
    private lateinit var target: PlatformBuffer
    private lateinit var encoded: PlatformBuffer
    private var byteCount = 0
    private lateinit var encodedBytes: ByteArray
    private var lone = false
    private var proof: Utf8Checked = Utf8Checked.Empty
    private var proven = false

    @Setup
    fun setup() {
        if (profile == "polluted") pollute()
        text = textOf(content, chars)
        lone = content == "lone"
        val size = MAX_BYTES_PER_CHAR * chars + Long.SIZE_BYTES
        val allocate: (Int) -> PlatformBuffer =
            when (buffer) {
                "heap" -> { n -> BufferFactory.managed().allocate(n.bytes) }
                "addressless" -> { n -> AddresslessDirectBuffer(ByteBuffer.allocateDirect(n)) }
                else -> { n -> BufferFactory.Default.allocate(n.bytes) }
            }
        target = allocate(size)
        encoded = allocate(size)
        encoded.writeText(text, Utf8.Lenient)
        byteCount = encoded.position()
        (Utf8Checked.of(encoded, 0, byteCount) as? Utf8Check.Valid)?.let {
            proof = it.proof
            proven = true
        }
        encodedBytes = ByteArray(byteCount) { encoded.get(it) } // absolute reads: the position stays at the end for the decode rows
    }

    @Benchmark
    fun encodeLenient(): Int {
        target.position(0)
        target.writeText(text, Utf8.Lenient)
        return target.position()
    }

    @Benchmark
    fun encodeStrict(): Int {
        target.position(0)
        if (lone) {
            target.writeText(text, Utf8.Checked)
        } else {
            target.writeText(text, Utf8.Strict)
        }
        return target.position()
    }

    /** `writeText(UTF-8)`, which throws on lone surrogates: those cells write nothing. */
    @Benchmark
    fun encodeWriteString(): Int {
        target.position(0)
        if (!lone) target.writeText(text)
        return target.position()
    }

    @Benchmark
    fun decodeLenient(): String {
        encoded.resetForRead()
        return encoded.readText(byteCount, Utf8.Lenient)
    }

    /** `readText(proof)`: the same bytes after the validator accepted them, decoded without checking again. */
    @Benchmark
    fun decodeChecked(): String {
        encoded.resetForRead()
        if (!proven) return ""
        return encoded.readText(proof)
    }

    @Benchmark
    fun decodeStrict(): String {
        encoded.resetForRead()
        return if (lone) "" else encoded.readText(byteCount, Utf8.Strict)
    }

    /** The default write: strict. */
    @Benchmark
    fun encodeDefault(): Int {
        target.position(0)
        if (!lone) target.writeText(text)
        return target.position()
    }

    /** Validation of the encoded bytes without building a String: the scan the strict path runs before it decodes. */
    @Benchmark
    fun validateOnly(): Int = Utf8TextDecoder.firstMalformedOffset(encodedBytes, 0, byteCount)

    @Benchmark
    fun sizeLenient(): Int = Utf8.Lenient.size(text)

    @Benchmark
    fun sizeStrict(): Int =
        if (lone) {
            (Utf8.Checked.size(text) as? TextOutcome.Bytes)?.count ?: -1
        } else {
            Utf8.Strict.size(text)
        }

    private fun pollute() {
        val wide = "漢字かな"
        var sum = 0
        repeat(POLLUTE_CALLS) { sum += wide[it % wide.length].code }
        sink = sum
        sinkText = "%7.1f".format(FORMATTED)
    }

    private companion object {
        const val MAX_BYTES_PER_CHAR = 4
        const val POLLUTE_CALLS = 50
        const val FORMATTED = 3.5
        var sink = 0
        var sinkText = ""
    }
}

private class AddresslessDirectBuffer(
    byteBuffer: ByteBuffer,
) : BaseJvmBuffer(byteBuffer) {
    override fun slice(byteOrder: ByteOrder): PlatformBuffer = AddresslessDirectBuffer(byteBuffer.slice())

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer =
        AddresslessDirectBuffer(
            (byteBuffer.duplicate() as java.nio.Buffer).limit(offset + length).position(offset).let { (it as ByteBuffer).slice() },
        )
}

private const val MIXED = "éあ😀"

/** The same texts as the correctness matrix: exact [length] chars, no pair cut by the end. */
@Suppress("CyclomaticComplexMethod") // one branch per content kind: the matrix's data table, not logic
private fun textOf(
    content: String,
    length: Int,
): String {
    val chars = CharArray(length) { 'a' + (it % 26) }

    fun fill(unit: String) {
        for (i in chars.indices) chars[i] = unit[i % unit.length]
    }

    fun place(
        segment: String,
        at: Int,
    ) {
        for (k in segment.indices) if (at + k < length) chars[at + k] = segment[k]
    }
    when (content) {
        "latin1" -> fill("ÄÖüßéñ")
        "cjk" -> fill("漢字かな")
        "emoji" -> fill("😀🚀")
        "mixedStart" -> place(MIXED, 0)
        "mixedMiddle" -> place(MIXED, length / 2)
        "mixedEnd" -> place(MIXED, maxOf(0, length - MIXED.length))
        "lone" -> if (length > 0) chars[length / 2] = Char(LONE_HIGH)
    }
    if (length > 0 && content != "lone" && chars[length - 1].isHighSurrogate()) chars[length - 1] = 'x'
    return chars.concatToString()
}

private const val LONE_HIGH = 0xD83D
