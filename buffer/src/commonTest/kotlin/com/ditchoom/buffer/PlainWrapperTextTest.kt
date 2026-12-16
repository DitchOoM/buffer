package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A [WriteBuffer] that only delegates, with none of the text machinery, takes text in the same bytes a buffer does. */
class PlainWrapperTextTest {
    private class Plain(
        val inner: PlatformBuffer,
    ) : WriteBuffer by inner

    private val texts =
        listOf(
            "",
            "a",
            "sensors/room-12",
            "Größe café",
            "传感器/温度",
            "😀🎉",
            charArrayOf('a', Char(0xD800), 'b').concatToString(),
            charArrayOf('x', Char(0xDBFF)).concatToString(),
            charArrayOf(Char(0xDC00), Char(0xD800)).concatToString(),
            "a é 世 😀",
        )

    @Test
    fun theBytesAreTheOnesABufferWrites() {
        for (text in texts) {
            val expected = Utf8TextEncoder.encodeSubstituting(text)
            val wrapper = Plain(BufferFactory.Default.allocate((expected.size + 2).bytes))
            wrapper.writeByte(7)
            wrapper.writeText(text, Utf8.Lenient)
            assertEquals(1 + expected.size, wrapper.position(), "position after lenient text of ${text.map { it.code }}")
            wrapper.inner.resetForRead()
            wrapper.inner.readByte()
            assertContentEquals(expected, wrapper.inner.readByteArray(expected.size))
            wrapper.inner.freeNativeMemory()
        }
    }

    @Test
    fun writeStringAndStrictAgreeAndAMalformedTextWritesNothing() {
        for (text in texts) {
            val wrapper = Plain(BufferFactory.Default.allocate(64.bytes))
            if (Utf8TextEncoder.firstMalformedIndex(text) >= 0) {
                assertEquals(0, wrapper.position())
                val outcome = wrapper.writeText(text, Utf8.Checked)
                assertEquals(TextOutcome.Malformed(Utf8TextEncoder.firstMalformedIndex(text)), outcome)
                assertEquals(0, wrapper.position(), "a refused write moved the position")
            } else {
                val size = text.utf8Size()
                wrapper.writeText(text)
                wrapper.writeText(text, Utf8.Strict)
                assertEquals(TextOutcome.Bytes(size), wrapper.writeText(text, Utf8.Checked))
                assertEquals(3 * size, wrapper.position())
                wrapper.inner.resetForRead()
                repeat(3) { assertEquals(text, wrapper.inner.readText(size)) }
            }
            wrapper.inner.freeNativeMemory()
        }
    }

    @Test
    fun aTextThatDoesNotFitThrowsBeforeWritingAnything() {
        val wrapper = Plain(BufferFactory.Default.allocate(4.bytes))
        wrapper.writeByte(7)
        assertFailsWith<BufferOverflowException> { wrapper.writeText("abcd") }
        assertFailsWith<BufferOverflowException> { wrapper.writeText("ab中", Utf8.Lenient) }
        assertEquals(1, wrapper.position())
        wrapper.inner.freeNativeMemory()
    }
}
