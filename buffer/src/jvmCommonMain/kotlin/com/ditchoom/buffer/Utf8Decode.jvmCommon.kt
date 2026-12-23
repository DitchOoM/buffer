// UTF-8 is defined in bit patterns (lead-byte ranges, the 0x3F continuation mask, the surrogate and
// 0x10FFFF limits); naming each would obscure the decode rather than clarify it.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CharsetDecoder
import java.nio.charset.CodingErrorAction
import java.nio.charset.MalformedInputException

/**
 * How this runtime decodes UTF-8 text that is not all ASCII.
 *
 * Chosen per runtime from measurements: HotSpot's C2 runs [Utf8DecodeScratch]'s array loop faster
 * than its own `CharsetDecoder` at every size. ART runs the same loop at ~3.5 ns per char, slower
 * than its ICU-backed `CharsetDecoder` once text is long enough to amortize ICU's ~0.8 µs JNI
 * setup, so ART hands long text to the platform decoder.
 */
internal sealed class Utf8DecodeStrategy {
    /** The array loop at every length. */
    object ArrayLoop : Utf8DecodeStrategy()

    /** The array loop below [minBytes]; the platform `CharsetDecoder` from [minBytes] up. */
    class PlatformDecoderFrom(
        val minBytes: Int,
    ) : Utf8DecodeStrategy()
}

internal expect val utf8DecodeStrategy: Utf8DecodeStrategy

/** Bytes and chars a thread keeps between reads (1 MiB of staging, 2 MiB of chars at most); longer reads use one-off arrays. */
private const val MAX_RETAINED = 1024 * 1024
private const val ASCII_PROBE = 64
private const val REPLACEMENT = '\uFFFD'
private const val INITIAL = 256

/**
 * Per-thread state behind [BaseJvmBuffer.readText]: the staging array for buffers whose bytes are
 * not in an accessible heap array (direct, FFM, read-only), the char array the decode writes, and
 * the platform decoder [Utf8DecodeStrategy.PlatformDecoderFrom] uses. `readText` is non-suspending
 * and runs start to finish on one thread, so nothing here is shared across threads or calls.
 */
internal class Utf8DecodeScratch {
    @Suppress("NoByteArrayInProd") // String(byte[], ISO_8859_1) and the JDK decoders read only arrays
    private var staging = ByteArray(INITIAL)
    private var stagingView: ByteBuffer = ByteBuffer.wrap(staging)
    private var chars = CharArray(INITIAL)
    private var charView: CharBuffer = CharBuffer.wrap(chars)
    private val platformDecoder: CharsetDecoder =
        Charsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)

    /**
     * Decodes `source[start, start + length)` as strict UTF-8 without moving [source]'s position.
     * Throws [CharacterCodingException] on ill-formed input; the caller owns the canonical answer.
     */
    @Suppress("ReturnCount")
    fun decode(
        owner: BaseJvmBuffer,
        start: Int,
        length: Int,
        absolute: Boolean = false,
    ): String {
        val source = owner.byteBuffer
        val strategy = utf8DecodeStrategy
        if (strategy is Utf8DecodeStrategy.PlatformDecoderFrom && length >= strategy.minBytes) {
            return decodeWithPlatform(stage(owner, start, length, absolute), length)
        }
        val staged = !source.hasArray()
        val array = if (staged) stage(owner, start, length, absolute) else source.array()
        val offset = if (staged) 0 else source.arrayOffset() + start
        // A text that opens with ASCII is usually ASCII (JSON, HTTP, MQTT topics): the JDK's intrinsified
        // decode runs 3-4x the array loop there. Its result is trusted only when it holds no U+FFFD, the one
        // character it substitutes for ill-formed input (a literal U+FFFD in the text takes the exact loop).
        if (strategy === Utf8DecodeStrategy.ArrayLoop) jdkDecodeIfAsciiLed(array, offset, length)?.let { return it }
        val ascii = Utf8AsciiScan.prefix(array, offset, length)
        if (ascii == length) return String(array, offset, length, Charsets.ISO_8859_1)
        val out = charsFor(length)
        return String(out, 0, decodeArray(array, offset, length, ascii, out))
    }

    private fun jdkDecodeIfAsciiLed(
        array: ByteArray,
        offset: Int,
        length: Int,
    ): String? {
        val probe = if (length < ASCII_PROBE) length else ASCII_PROBE
        if (Utf8AsciiScan.prefix(array, offset, probe) != probe) return null
        val text = String(array, offset, length, Charsets.UTF_8)
        return if (text.indexOf(REPLACEMENT) < 0) text else null
    }

    /**
     * `array[offset, offset + length)` decoded as UTF-8 that a validator already accepted: no check of any kind, so no ill-formed
     * branch and no U+FFFD scan. Undefined on bytes the validator did not accept.
     */
    fun decodeTrusted(
        array: ByteArray,
        offset: Int,
        length: Int,
    ): String {
        // As in decode: a text that opens with ASCII is usually ASCII, and the JDK's intrinsified decode is one pass over it. Here its
        // result is final: the bytes are well-formed, so there is no U+FFFD to look for afterwards.
        val probe = if (length < ASCII_PROBE) length else ASCII_PROBE
        if (Utf8AsciiScan.prefix(array, offset, probe) == probe) return String(array, offset, length, Charsets.UTF_8)
        val ascii = Utf8AsciiScan.prefix(array, offset, length)
        val out = charsFor(length)
        return String(out, 0, decodeArrayTrusted(array, offset, length, ascii, out))
    }

    /** [decodeTrusted] over `source[start, start + length)` of [owner], staging native memory by one bulk copy. */
    fun decodeTrusted(
        owner: BaseJvmBuffer,
        start: Int,
        length: Int,
    ): String {
        val source = owner.byteBuffer
        return if (source.hasArray()) {
            decodeTrusted(source.array(), source.arrayOffset() + start, length)
        } else {
            decodeTrusted(stage(owner, start, length, absolute = true), 0, length)
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun decodeArrayTrusted(
        array: ByteArray,
        offset: Int,
        length: Int,
        ascii: Int,
        out: CharArray,
    ): Int {
        for (i in 0 until ascii) out[i] = array[offset + i].toInt().toChar()
        var count = ascii
        var pos = offset + ascii
        val end = offset + length
        while (pos < end) {
            val b0 = array[pos].toInt()
            if (b0 >= 0) {
                out[count++] = b0.toChar()
                pos++
                continue
            }
            val lead = b0 and 0xFF
            when {
                lead < 0xE0 -> {
                    out[count++] = (((lead and 0x1F) shl 6) or (array[pos + 1].toInt() and 0x3F)).toChar()
                    pos += 2
                }
                lead < 0xF0 -> {
                    val b1 = array[pos + 1].toInt() and 0x3F
                    val b2 = array[pos + 2].toInt() and 0x3F
                    out[count++] = (((lead and 0x0F) shl 12) or (b1 shl 6) or b2).toChar()
                    pos += 3
                }
                else -> {
                    val scalar =
                        ((lead and 0x07) shl 18) or ((array[pos + 1].toInt() and 0x3F) shl 12) or
                            ((array[pos + 2].toInt() and 0x3F) shl 6) or (array[pos + 3].toInt() and 0x3F)
                    out[count++] = (0xD7C0 + (scalar ushr 10)).toChar()
                    out[count++] = (0xDC00 or (scalar and 0x3FF)).toChar()
                    pos += 4
                }
            }
        }
        return count
    }

    /** Strict UTF-8 of `array[offset, offset + length)`; throws [CharacterCodingException] when it is ill-formed. */
    fun decodeArrayRange(
        array: ByteArray,
        offset: Int,
        length: Int,
    ): String {
        // HotSpot only (the ArrayLoop runtimes): the JDK's own intrinsic decode substitutes U+FFFD for ill-formed bytes, so none in
        // the result means it was well-formed. ART's String(bytes, UTF_8) plus that scan took 1.7x the array path's time at 64 KiB.
        if (utf8DecodeStrategy === Utf8DecodeStrategy.ArrayLoop) {
            val text = String(array, offset, length, Charsets.UTF_8)
            if (text.indexOf('\uFFFD') < 0) return text
        }
        val ascii = Utf8AsciiScan.prefix(array, offset, length)
        if (ascii == length) return String(array, offset, length, Charsets.ISO_8859_1)
        val out = charsFor(length)
        return String(out, 0, decodeArray(array, offset, length, ascii, out))
    }

    /**
     * `source[start, start + length)` copied into the staging array (a one-off array past
     * [MAX_RETAINED]); [source]'s position is restored. The copy stays valid until the next call. With [absolute], the bytes
     * are copied by absolute index and [source]'s position is not touched at all, so a base other views share is not disturbed.
     */
    @Suppress("NoByteArrayInProd") // the one staging copy the JDK's array-only decoders need
    fun stage(
        owner: BaseJvmBuffer,
        start: Int,
        length: Int,
        absolute: Boolean = false,
    ): ByteArray {
        val source = owner.byteBuffer
        val target =
            when {
                length <= staging.size -> staging
                length <= MAX_RETAINED -> {
                    staging = ByteArray(maxOf(length, minOf(staging.size * 2, MAX_RETAINED)))
                    stagingView = ByteBuffer.wrap(staging)
                    staging
                }
                else -> ByteArray(length)
            }
        if (source.hasArray()) {
            System.arraycopy(source.array(), source.arrayOffset() + start, target, 0, length)
        } else if (absolute) {
            copyByteBufferRangeToArray(owner, start, target, 0, length)
        } else {
            // Relative bulk get, then restore: the absolute overload needs JDK 13 / Android API 34.
            val view = source as Buffer
            val position = view.position()
            view.position(start)
            source.get(target, 0, length)
            view.position(position)
        }
        return target
    }

    private fun viewOf(array: ByteArray): ByteBuffer = if (array === staging) stagingView else ByteBuffer.wrap(array)

    private fun charsFor(length: Int): CharArray {
        if (length <= chars.size) return chars
        val grown = CharArray(maxOf(length, minOf(chars.size * 2, MAX_RETAINED)))
        if (length <= MAX_RETAINED) {
            chars = grown
            charView = CharBuffer.wrap(grown)
        }
        return grown
    }

    /**
     * The array loop into [out], returning the char count: `array[offset, offset + ascii)` is
     * known ASCII and is widened as-is; the rest decodes one scalar at a time with the checks the
     * JDK's REPORT decoder makes (overlongs, surrogates, > U+10FFFF, bad or missing continuation
     * bytes). UTF-8 never yields more chars than bytes, so [length] chars always fit. The String is
     * built by the caller: inlined here, its constructor's profile shaped this loop's compile.
     */
    @Suppress("CyclomaticComplexMethod", "ThrowsCount", "LongMethod", "NestedBlockDepth")
    private fun decodeArray(
        array: ByteArray,
        offset: Int,
        length: Int,
        ascii: Int,
        out: CharArray,
    ): Int {
        for (i in 0 until ascii) out[i] = array[offset + i].toInt().toChar()
        var count = ascii
        var pos = offset + ascii
        val end = offset + length
        while (pos < end) {
            val b0 = array[pos].toInt()
            if (b0 >= 0) {
                out[count++] = b0.toChar()
                pos++
                continue
            }
            val lead = b0 and 0xFF
            when {
                lead < 0xC2 -> throw MalformedInputException(1) // continuation byte, or C0/C1 overlong
                lead < 0xE0 -> {
                    if (end - pos < 2) throw MalformedInputException(1)
                    val b1 = array[pos + 1].toInt()
                    if (b1 and 0xC0 != 0x80) throw MalformedInputException(1)
                    out[count++] = (((lead and 0x1F) shl 6) or (b1 and 0x3F)).toChar()
                    pos += 2
                }
                lead < 0xF0 -> {
                    if (end - pos < 3) throw MalformedInputException(1)
                    val b1 = array[pos + 1].toInt() and 0xFF
                    val b2 = array[pos + 2].toInt()
                    if (b1 and 0xC0 != 0x80 || b2 and 0xC0 != 0x80) throw MalformedInputException(1)
                    if (lead == 0xE0 && b1 < 0xA0) throw MalformedInputException(1) // overlong
                    if (lead == 0xED && b1 >= 0xA0) throw MalformedInputException(1) // surrogate
                    out[count++] = (((lead and 0x0F) shl 12) or ((b1 and 0x3F) shl 6) or (b2 and 0x3F)).toChar()
                    pos += 3
                }
                lead < 0xF5 -> {
                    if (end - pos < 4) throw MalformedInputException(1)
                    val b1 = array[pos + 1].toInt() and 0xFF
                    val b2 = array[pos + 2].toInt()
                    val b3 = array[pos + 3].toInt()
                    if (b1 and 0xC0 != 0x80 || b2 and 0xC0 != 0x80 || b3 and 0xC0 != 0x80) {
                        throw MalformedInputException(1)
                    }
                    if (lead == 0xF0 && b1 < 0x90) throw MalformedInputException(1) // overlong
                    if (lead == 0xF4 && b1 >= 0x90) throw MalformedInputException(1) // > U+10FFFF
                    val scalar =
                        ((lead and 0x07) shl 18) or ((b1 and 0x3F) shl 12) or ((b2 and 0x3F) shl 6) or (b3 and 0x3F)
                    out[count++] = (0xD7C0 + (scalar ushr 10)).toChar() // high surrogate
                    out[count++] = (0xDC00 or (scalar and 0x3FF)).toChar() // low surrogate
                    pos += 4
                }
                else -> throw MalformedInputException(1) // F5..FF lead no scalar
            }
        }
        return count
    }

    /** The platform decoder over `array[0, length)` (a staged copy), into the retained chars. */
    private fun decodeWithPlatform(
        array: ByteArray,
        length: Int,
    ): String {
        val input = viewOf(array)
        (input as Buffer).clear()
        input.limit(length)
        val output =
            if (length <= MAX_RETAINED) {
                charsFor(length)
                charView
            } else {
                CharBuffer.allocate(length)
            }
        (output as Buffer).clear()
        val decoder = platformDecoder
        decoder.reset()
        val result = decoder.decode(input, output, true)
        if (result.isError) result.throwException()
        val flushed = decoder.flush(output)
        if (flushed.isError) flushed.throwException()
        return String(output.array(), 0, output.position())
    }
}

/**
 * The ASCII scan in front of [Utf8DecodeScratch]'s decode. Plain array reads only: a
 * `ByteBuffer.getLong` scan goes through `ScopedMemoryAccess`, which C2 declines to inline while
 * its session class is still unloaded, leaving an out-of-line call per word (measured 40 → 70 ns
 * on 46 bytes, arm64, in the forks where it happened). the JVM replaces this with word reads.
 */
internal expect object Utf8AsciiScan {
    /** Length of the run of ASCII bytes `array[offset, offset + length)` opens with. */
    fun prefix(
        array: ByteArray,
        offset: Int,
        length: Int,
    ): Int
}

internal val utf8DecodeScratch: ThreadLocal<Utf8DecodeScratch> =
    object : ThreadLocal<Utf8DecodeScratch>() {
        override fun initialValue() = Utf8DecodeScratch()
    }
