package com.ditchoom.buffer

import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.Utf8
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Locks the behaviour of the native UTF-8 write fast path (encodeUtf8ToNative), which replaces the
 * per-byte CharsetEncoder loop for native-backed buffers. Runs on the base JVM classpath
 * (DirectJvmBuffer / Unsafe) and, via jvmFfmTest, on the FFM buffers (FfmBuffer / FfmAutoBuffer).
 */
class WriteStringDirectUtf8Test {
    private fun roundTrip(text: String) {
        val bytes = text.encodeToByteArray()
        val buffer = BufferFactory.Default.allocate(bytes.size.bytes)
        buffer.writeText(text)
        assertEquals(bytes.size, buffer.position(), "encoded byte count for \"$text\"")
        buffer.resetForRead()
        assertEquals(text, buffer.readText(bytes.size))
    }

    @Test
    fun `ascii round-trips`() = roundTrip("hello, websocket!")

    @Test
    fun `two-byte round-trips`() = roundTrip("éüñ café")

    @Test
    fun `three-byte round-trips`() = roundTrip("世界 界世")

    @Test
    fun `four-byte surrogate pairs round-trip`() = roundTrip("😀🎉🚀 mixed 世 é a")

    @Test
    fun `deterministic (FFM on JVM 21) buffer round-trips multibyte`() {
        // The websocket's frame path uses BufferFactory.deterministic() — the buffer this fix targets.
        val text = "é世😀 deterministic"
        val bytes = text.encodeToByteArray()
        BufferFactory.deterministic().allocate(bytes.size.bytes).use { buffer ->
            buffer.writeText(text)
            assertEquals(bytes.size, buffer.position())
            buffer.resetForRead()
            assertEquals(text, buffer.readText(bytes.size))
        }
    }

    @Test
    fun `lone high surrogate throws`() {
        val buffer = BufferFactory.Default.allocate(8.bytes)
        assertFailsWith<MalformedTextException.UnpairedSurrogate> {
            buffer.writeText("a\uD83Db", Utf8.Strict) // high surrogate not followed by a low one
        }
    }

    @Test
    fun `lone low surrogate throws`() {
        val buffer = BufferFactory.Default.allocate(8.bytes)
        assertFailsWith<MalformedTextException.UnpairedSurrogate> {
            buffer.writeText("a\uDE00b", Utf8.Strict) // unpaired low surrogate
        }
    }

    @Test
    fun `trailing high surrogate at end of input throws`() {
        val buffer = BufferFactory.Default.allocate(8.bytes)
        assertFailsWith<MalformedTextException.UnpairedSurrogate> {
            buffer.writeText("ab\uD83D", Utf8.Strict)
        }
    }

    // Long text is encoded a window of chars at a time with 8-byte ASCII runs: every lead length
    // around the window edge, ASCII runs of every alignment, and each scalar width.
    private fun longText(lead: Int): String {
        val tail = "😀".repeat(300) + "x".repeat(17) + "é世😀z"
        return "a".repeat(lead) + "😀é世" + "b".repeat(lead % 9) + tail
    }

    @Test
    fun `long text matches the JDK encoder at every offset around the window edge`() {
        for (lead in (0..20) + (496..532)) {
            // Latin-1 then a long UTF-16 rest (the window), Latin-1 then a short one (in place).
            for (text in listOf(longText(lead), "ü".repeat(lead) + "a".repeat(lead) + "世😀é")) {
                matchesJdk(text, lead)
            }
        }
    }

    private fun matchesJdk(
        text: String,
        lead: Int,
    ) {
        val bytes = text.encodeToByteArray()
        for (input in listOf<CharSequence>(text, StringBuilder(text))) {
            val buffer = BufferFactory.Default.allocate(bytes.size.bytes) // exact fit: runs end at the limit
            buffer.writeText(input)
            assertEquals(bytes.size, buffer.position(), "lead=$lead")
            buffer.resetForRead()
            assertEquals(bytes.toList(), buffer.readByteArray(bytes.size).toList(), "lead=$lead")
        }
    }

    @Test
    fun `long text substitutes unpaired surrogates on both sides of the window edge`() {
        for (lead in 505..516) {
            val text = "a".repeat(lead) + "\uD800" + "b" + "\uDC00" + "c".repeat(40) + "\uD83D"
            val expected = text.replace("\uD800", "\uFFFD").replace("\uDC00", "\uFFFD").replace("\uD83D", "\uFFFD")
            val bytes = expected.encodeToByteArray()
            val buffer = BufferFactory.Default.allocate(bytes.size.bytes)
            buffer.writeText(text, Utf8.Lenient)
            buffer.resetForRead()
            assertEquals(bytes.toList(), buffer.readByteArray(bytes.size).toList(), "lead=$lead")
        }
    }

    @Test
    fun `long text with an unpaired surrogate past the first window throws`() {
        val buffer = BufferFactory.Default.allocate(4096.bytes)
        assertFailsWith<MalformedTextException.UnpairedSurrogate> {
            buffer.writeText("a".repeat(600) + "\uDE00" + "b".repeat(10), Utf8.Strict)
        }
        assertEquals(0, buffer.position())
    }

    @Test
    fun `long text one byte short of room throws overflow inside an ascii run`() {
        for (short in 1..9) {
            val text = "q".repeat(700)
            val buffer = BufferFactory.Default.allocate((text.length - short).bytes)
            assertFailsWith<BufferOverflowException> { buffer.writeText(text) }
            assertEquals(0, buffer.position())
        }
    }
}
