package com.ditchoom.buffer.conformance

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.CharacterDecodingException
import com.ditchoom.buffer.DecodedText
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.StreamingStringDecoder
import com.ditchoom.buffer.StreamingStringDecoderConfig
import com.ditchoom.buffer.TextOutcome
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readString
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.use
import com.ditchoom.buffer.writeBytes
import com.ditchoom.buffer.writeString
import com.ditchoom.buffer.writeText
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.fail

// Public-API harness shared by the UTF-8 tables. Nothing here reaches into library internals.

/** `"EF BB BF"` to bytes. Hand-rolled so a hex-codec bug cannot hide a UTF-8 bug (or the reverse). */
fun hexBytes(spec: String): ByteArray {
    val parts = spec.trim().split(' ').filter { it.isNotEmpty() }
    return ByteArray(parts.size) { parts[it].toInt(16).toByte() }
}

/** [n] U+FFFD characters. */
fun fffd(n: Int): String = "\uFFFD".repeat(n)

/** A lone UTF-16 code unit as a String, built from its code so no source literal can be normalised. */
fun unit(code: Int): String = code.toChar().toString()

fun codePoint(cp: Int): String {
    val sb = StringBuilder()
    Utf8Oracle.appendCodePoint(sb, cp)
    return sb.toString()
}

private val factories =
    listOf(
        "default" to BufferFactory.Default,
        "managed" to BufferFactory.managed(),
        "deterministic" to BufferFactory.deterministic(),
    )

/**
 * Hands [block] the bytes at position 0 of a plain buffer (limit == size) and of a slice whose memory starts three
 * bytes into a larger buffer, for every buffer factory the library offers.
 */
fun forEachReadBuffer(
    data: ByteArray,
    block: (label: String, buffer: ReadBuffer) -> Unit,
) {
    for ((name, factory) in factories) {
        factory.allocate((data.size + 8).bytes).use { buffer ->
            buffer.writeBytes(data)
            buffer.resetForRead()
            block(name, buffer)
        }
        factory.allocate((data.size + 11).bytes).use { buffer ->
            buffer.writeBytes(byteArrayOf(0x7F, -1, -128))
            buffer.writeBytes(data)
            buffer.resetForRead()
            buffer.position(3)
            block("$name/slice", buffer.slice())
        }
    }
}

fun readBufferOf(data: ByteArray): ReadBuffer {
    val b = BufferFactory.Default.allocate((data.size + 1).bytes)
    b.writeBytes(data)
    b.resetForRead()
    return b
}

/** Decodes [data] under all three policies, on every buffer, and holds every result to [expected] / [malformedAt]. */
fun checkDecodeEverywhere(
    data: ByteArray,
    expected: String,
    malformedAt: Int,
) {
    val n = data.size
    forEachReadBuffer(data) { label, buffer ->
        assertEquals(expected, buffer.readText(n, Utf8.Lenient), "lenient [$label]")
        assertEquals(n, buffer.position(), "lenient consumes the window [$label]")
        buffer.position(0)
        if (malformedAt < 0) {
            assertEquals(expected, buffer.readText(n, Utf8.Strict), "strict [$label]")
            assertEquals(n, buffer.position(), "strict consumes the window [$label]")
            buffer.position(0)
            assertEquals(DecodedText.Text(expected), buffer.readText(n, Utf8.Checked), "checked [$label]")
            assertEquals(n, buffer.position(), "checked consumes the window [$label]")
        } else {
            val e = assertFailsWith<MalformedTextException.IllFormedBytes>("strict [$label]") { buffer.readText(n, Utf8.Strict) }
            assertEquals(malformedAt, e.byteOffset, "strict offset [$label]")
            assertEquals(0, buffer.position(), "strict rejection is atomic [$label]")
            assertEquals(DecodedText.Malformed(malformedAt), buffer.readText(n, Utf8.Checked), "checked [$label]")
            assertEquals(0, buffer.position(), "checked rejection is atomic [$label]")
        }
        buffer.position(0)
        checkReadStringUtf8(buffer, n, expected, malformedAt, label)
    }
}

/** Streams [data] cut at every offset (and byte by byte); lenient must equal [expected], strict must fail iff ill-formed. */
fun checkStreamingEverySplit(
    data: ByteArray,
    expected: String,
    malformedAt: Int,
) {
    val n = data.size
    for (k in 0..n) {
        val cuts = intArrayOf(0, k, n)
        assertEquals(expected, streamLenient(data, cuts), "streaming REPLACE split at $k of $n")
        streamStrict(data, cuts, malformedAt >= 0, "split at $k of $n")
    }
    val each = IntArray(n + 1) { it }
    assertEquals(expected, streamLenient(data, each), "streaming REPLACE byte by byte")
    streamStrict(data, each, malformedAt >= 0, "byte by byte")
}

private fun streamLenient(
    data: ByteArray,
    cuts: IntArray,
): String {
    val decoder = StreamingStringDecoder(StreamingStringDecoderConfig.LENIENT)
    val out = StringBuilder()
    try {
        for (i in 1 until cuts.size) decoder.decode(readBufferOf(data.copyOfRange(cuts[i - 1], cuts[i])), out)
        decoder.finish(out)
    } finally {
        decoder.close()
    }
    return out.toString()
}

private fun streamStrict(
    data: ByteArray,
    cuts: IntArray,
    illFormed: Boolean,
    label: String,
) {
    val decoder = StreamingStringDecoder(StreamingStringDecoderConfig.DEFAULT)
    val out = StringBuilder()
    var threw = false
    try {
        for (i in 1 until cuts.size) decoder.decode(readBufferOf(data.copyOfRange(cuts[i - 1], cuts[i])), out)
        decoder.finish(out)
    } catch (e: CharacterDecodingException) {
        threw = true
    } finally {
        decoder.close()
    }
    if (illFormed &&
        !threw
    ) {
        fail("streaming REPORT accepted ill-formed input ($label), produced \"${out.toString().map { it.code.toString(16) }}\"")
    }
    if (!illFormed && threw) fail("streaming REPORT rejected well-formed input ($label)")
}

/** The size/write/read contract of one encode of [text], under the three policies, against [expected] bytes. */
fun checkEncode(
    text: String,
    expected: ByteArray,
    unpairedAt: Int,
) {
    assertEquals(expected.size, Utf8.Lenient.size(text), "Lenient.size")
    for ((name, factory) in factories) {
        factory.allocate((expected.size + 6).bytes).use { buffer ->
            buffer.writeText(text, Utf8.Lenient)
            assertEquals(expected.size, buffer.position(), "lenient wrote size() bytes [$name]")
            buffer.resetForRead()
            assertContentEquals(expected, buffer.readByteArray(expected.size), "lenient bytes [$name]")
        }
        factory.allocate((expected.size + 6).bytes).use { buffer ->
            if (unpairedAt < 0) {
                buffer.writeText(text, Utf8.Strict)
                assertEquals(expected.size, buffer.position(), "strict wrote size() bytes [$name]")
                buffer.resetForRead()
                assertContentEquals(expected, buffer.readByteArray(expected.size), "strict bytes [$name]")
            } else {
                val e =
                    assertFailsWith<MalformedTextException.UnpairedSurrogate>(
                        "strict write [$name]",
                    ) { buffer.writeText(text, Utf8.Strict) }
                assertEquals(unpairedAt, e.charIndex, "strict write index [$name]")
                assertEquals(0, buffer.position(), "strict write is atomic [$name]")
                val s = assertFailsWith<MalformedTextException.UnpairedSurrogate>("strict size [$name]") { Utf8.Strict.size(text) }
                assertEquals(unpairedAt, s.charIndex, "strict size index [$name]")
            }
        }
        factory.allocate((expected.size + 6).bytes).use { buffer ->
            val outcome = buffer.writeText(text, Utf8.Checked)
            if (unpairedAt < 0) {
                assertEquals(TextOutcome.Bytes(expected.size), outcome, "checked write [$name]")
                assertEquals(TextOutcome.Bytes(expected.size), Utf8.Checked.size(text), "checked size [$name]")
            } else {
                assertEquals(TextOutcome.Malformed(unpairedAt), outcome, "checked write [$name]")
                assertEquals(0, buffer.position(), "checked write is atomic [$name]")
                assertEquals(TextOutcome.Malformed(unpairedAt), Utf8.Checked.size(text), "checked size [$name]")
            }
        }
        factory.allocate((expected.size + 6).bytes).use { buffer ->
            // writeString(text) is the older member; its handling of an unpaired surrogate is platform-defined
            // (the JVM reports, the others substitute). Well-formed text is exact; an unpaired surrogate either
            // raises or is the same substitution writeText emits.
            val wrote =
                try {
                    buffer.writeString(text)
                    true
                } catch (
                    @Suppress("TooGenericExceptionCaught") e: Throwable,
                ) {
                    if (unpairedAt < 0) fail("writeString(UTF8) rejected well-formed text [$name]: $e")
                    false
                }
            if (wrote) {
                assertEquals(expected.size, buffer.position(), "writeString(UTF8) length [$name]")
                buffer.resetForRead()
                assertContentEquals(expected, buffer.readByteArray(expected.size), "writeString(UTF8) bytes [$name]")
            }
        }
    }
    assertIs<Int>(Utf8.Lenient.size(text))
}

/**
 * readString(length) is the older member. Its handling of ill-formed bytes is platform-defined (the
 * JVM reports, the others substitute), so the contract held here is the weakest that still catches a wrong
 * substitution: well-formed input decodes exactly; ill-formed input either raises or equals the maximal-subpart text.
 * readText is the member with a cross-platform contract for ill-formed bytes.
 */
fun checkReadStringUtf8(
    buffer: ReadBuffer,
    n: Int,
    expected: String,
    malformedAt: Int,
    label: String,
) {
    buffer.position(0)
    val got =
        try {
            buffer.readString(n)
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Throwable, // a JS TypeError is not an Exception
        ) {
            if (malformedAt < 0) fail("readString(UTF8) rejected well-formed bytes [$label]: $e")
            return
        }
    assertEquals(expected, got, "readString(UTF8) [$label]")
}
