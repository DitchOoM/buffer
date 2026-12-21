@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.UnsafeNumber::class)
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.toCPointer
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The one-pass C decode (validating) and the trusted C decode on native memory, against the reference decoder.
 * Every content class: lone surrogates, overlong forms, cut-off sequences, four-byte sequences, embedded NUL.
 */
class Utf8NativeOnePassTests {
    private fun nativeBuffer(
        bytes: ByteArray,
        pad: Int = 0,
    ): PlatformBuffer {
        val b = BufferFactory.deterministic().allocate((bytes.size + pad + 8).bytes)
        repeat(pad) { b.writeByte(0x7A) }
        b.writeBytes(bytes)
        check(b.nativeMemoryAccess != null)
        b.resetForRead()
        b.position(pad)
        b.setLimit(pad + bytes.size)
        return b
    }

    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    private val validTexts =
        listOf(
            "",
            "a",
            "ascii only, long enough to cross the eight byte widening step and then some more",
            "caf\u00e9 \u00fc\u00f1",
            "\u6f22\u5b57\u304b\u306a \u6f22\u5b57",
            "\uD83D\uDE00\uD83D\uDE80 emoji",
            "a\u0000b\u0000\u0000c",
            "\u0000",
            "\u007F\u0080\u07FF\u0800\uD7FF\uE000\uFFFF\uD800\uDC00\uDBFF\uDFFF",
            "\uFEFFbom first",
            "literal \uFFFD replacement",
        )

    @Test
    fun onePassDecodeEqualsReferenceOnValidText() {
        for (text in validTexts) {
            val bytes = text.encodeToByteArray()
            assertEquals(text, nativeBuffer(bytes, 3).also { it.position(3) }.readText(bytes.size, Utf8.Strict), text)
            assertEquals(text, nativeBuffer(bytes).readText(bytes.size, Utf8.Lenient), text)
        }
    }

    @Test
    fun trustedDecodeEqualsLenientOnValidText() {
        for (text in validTexts) {
            val bytes = text.encodeToByteArray()
            val buffer = nativeBuffer(bytes, 2)
            val proof = assertIs<Utf8Check.Valid>(Utf8Checked.of(buffer, 2, bytes.size)).proof
            assertEquals(nativeBuffer(bytes, 2).also { it.position(2) }.readText(bytes.size, Utf8.Lenient), buffer.readText(proof), text)
            assertEquals(2 + bytes.size, buffer.position())
        }
    }

    @Test
    fun trustedDecodeEqualsLenientOnRandomValidText() {
        val random = Random(1221)
        repeat(400) {
            val sb = StringBuilder()
            repeat(random.nextInt(0, 300)) {
                when (random.nextInt(4)) {
                    0 -> sb.append(random.nextInt(0x20, 0x7F).toChar())
                    1 -> sb.append(random.nextInt(0x80, 0x800).toChar())
                    2 -> sb.append(random.nextInt(0x800, 0xD800).toChar())
                    else -> {
                        val v = random.nextInt(0x10000, 0x110000) - 0x10000
                        sb.append((0xD800 + (v shr 10)).toChar()).append((0xDC00 + (v and 0x3FF)).toChar())
                    }
                }
            }
            val text = sb.toString()
            val bytes = text.encodeToByteArray()
            val buffer = nativeBuffer(bytes)
            val proof = assertIs<Utf8Check.Valid>(Utf8Checked.of(buffer, 0, bytes.size)).proof
            assertEquals(text, buffer.readText(proof))
        }
    }

    private val ill =
        mapOf(
            "lone continuation" to b(0x61, 0x80, 0x62),
            "overlong 2-byte" to b(0xC0, 0x80),
            "overlong 2-byte C1" to b(0xC1, 0xBF),
            "overlong 3-byte" to b(0xE0, 0x80, 0x80),
            "overlong 4-byte" to b(0xF0, 0x80, 0x80, 0x80),
            "encoded high surrogate" to b(0xED, 0xA0, 0x80),
            "encoded low surrogate" to b(0xED, 0xBF, 0xBF),
            "above 10FFFF" to b(0xF4, 0x90, 0x80, 0x80),
            "F5 lead" to b(0xF5, 0x80, 0x80, 0x80),
            "FF byte" to b(0xFF),
            "cut off 2-byte" to b(0x61, 0xC3),
            "cut off 3-byte" to b(0x61, 0xE2, 0x82),
            "cut off 4-byte" to b(0x61, 0xF0, 0x9F, 0x98),
            "bad continuation" to b(0xE2, 0x28, 0xA1),
            "NUL then bad" to b(0x00, 0x00, 0xFF, 0x00),
            "long ascii then bad" to ByteArray(70) { 0x41 } + b(0xC3),
        )

    @Test
    fun illFormedMatchesReferenceUnderEveryPolicy() {
        for ((name, bytes) in ill) {
            val reference = Utf8TextDecoder.decodeSubstituting(bytes, 0, bytes.size)
            assertEquals(reference, nativeBuffer(bytes).readText(bytes.size, Utf8.Lenient), "lenient $name")
            val strict = nativeBuffer(bytes)
            val expectedAt = Utf8TextDecoder.firstMalformedOffset(bytes, 0, bytes.size)
            val thrown = assertFailsWith<MalformedTextException.IllFormedBytes>(name) { strict.readText(bytes.size, Utf8.Strict) }
            assertEquals(expectedAt, thrown.byteOffset, "offset $name")
            assertEquals(0, strict.position(), "position unchanged $name")
            val offset = Utf8TextDecoder.firstMalformedOffset(bytes, 0, bytes.size)
            val check = Utf8Checked.of(nativeBuffer(bytes), 0, bytes.size)
            // A cut-off tail is Incomplete, anything else ill-formed is Malformed; a well-formed answer never happens here.
            check(check !is Utf8Check.Valid && offset >= 0) { "$name: $check at $offset" }
        }
    }

    @Test
    fun onePassCDecodeReturnsMinusOneOnIllFormed() {
        for ((name, bytes) in ill) {
            val buffer = nativeBuffer(bytes)
            val ptr = buffer.nativeMemoryAccess!!.nativeAddress.toCPointer<ByteVar>()!!
            assertNull(decodeUtf8Fast(ptr, bytes.size), name)
        }
    }

    /** The trusted C decode stays inside its range even for bytes that were never proven, so a changed buffer cannot overrun. */
    @Test
    fun trustedDecodeNeverReadsOrWritesOutsideItsRange() {
        val random = Random(77)
        repeat(2000) {
            val n = random.nextInt(0, 24)
            val bytes = ByteArray(n) { random.nextInt(256).toByte() }
            // A guard of 0xF0 lead bytes after the range would be read by an unbounded decoder.
            val buffer = BufferFactory.deterministic().allocate((n + 16).bytes)
            buffer.writeBytes(bytes)
            repeat(16) { buffer.writeByte(0xF0.toByte()) }
            val ptr = buffer.nativeMemoryAccess!!.nativeAddress.toCPointer<ByteVar>()!!
            val text = decodeUtf8Trusted(ptr, n)
            check(text.length <= n)
        }
    }
}
