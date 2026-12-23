package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The word-wise and by-address bodies of xorMask and readText on managed memory give what the byte-at-a-time definition gives:
 * every length around a word, every start of the mask, both byte orders, a window that does not start at 0, and ill-formed text.
 */
class ManagedBulkParityTest {
    private fun reference(
        source: ByteArray,
        from: Int,
        to: Int,
        mask: Int,
        maskOffset: Int,
    ): ByteArray {
        val out = source.copyOf()
        for (i in from until to) {
            val k = (i - from + maskOffset) and 3
            out[i] = (out[i].toInt() xor (mask ushr (24 - 8 * k))).toByte()
        }
        return out
    }

    @Test
    fun xorMaskEqualsTheByteDefinition() {
        val mask = 0x01A2B3C4
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            for (start in listOf(0, 1, 5)) {
                for (size in 0..40) {
                    for (maskOffset in 0..7) {
                        val source = ByteArray(start + size + 3) { (it * 7 + 1).toByte() }
                        val buffer = BufferFactory.managed().allocate(source.size.bytes, order)
                        buffer.writeBytes(source, 0, source.size)
                        buffer.position(start)
                        buffer.setLimit(start + size)
                        buffer.xorMask(mask, maskOffset)
                        val expected = reference(source, start, start + size, mask, maskOffset)
                        buffer.position(0)
                        buffer.setLimit(source.size)
                        val got = buffer.readByteArray(source.size)
                        assertEquals(expected.toList(), got.toList(), "$order start=$start size=$size maskOffset=$maskOffset")
                    }
                }
            }
        }
    }

    private fun textBuffer(vararg bytes: Int): PlatformBuffer {
        val buffer = BufferFactory.managed().allocate((bytes.size + 5).bytes)
        buffer.writeByte(0x7F)
        for (b in bytes) buffer.writeByte(b.toByte())
        buffer.resetForRead()
        buffer.position(1)
        return buffer
    }

    @Test
    fun readTextOfWellFormedBytesIsExactAndAdvances() {
        val text = "ascii, caf\u00e9, \u20ac, \uD83D\uDE00 and a longer run of plain text so that a word of 8 fits twice over"
        val encoded = text.encodeToByteArray()
        val buffer = BufferFactory.managed().allocate((encoded.size + 4).bytes)
        buffer.writeByte(0x7F)
        buffer.writeBytes(encoded, 0, encoded.size)
        buffer.resetForRead()
        buffer.position(1)
        assertEquals(text, buffer.readText(encoded.size))
        assertEquals(1 + encoded.size, buffer.position())
        buffer.position(1)
        assertEquals(text, buffer.readText(encoded.size, Utf8.Lenient))
        assertEquals("", buffer.readText(0))
    }

    @Test
    fun readTextOfIllFormedBytesKeepsItsAnswers() {
        val bad = textBuffer('a'.code, 'b'.code, 0xFF, 'c'.code)
        assertFailsWith<MalformedTextException> { bad.readText(4) }
        assertEquals(1, bad.position(), "a rejected read consumes nothing")
        assertEquals("ab\uFFFDc", bad.readText(4, Utf8.Lenient))
        val cut = textBuffer(0xE2, 0x82)
        assertFailsWith<MalformedTextException> { cut.readText(2) }
        assertFailsWith<BufferUnderflowException> { textBuffer('a'.code).readText(9) }
    }
}
