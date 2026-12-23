package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Known-answer tests for [ReadBuffer.crc32] (standard CRC-32: ISO 3309 / zlib / PNG, the variant
 * whose "123456789" check value is 0xCBF43926).
 */
class Crc32Test {
    private fun bufferOf(text: String): PlatformBuffer {
        val buffer = BufferFactory.Default.allocate(maxOf(1, text.length).bytes)
        if (text.isNotEmpty()) buffer.writeText(text)
        buffer.resetForRead()
        buffer.setLimit(text.length)
        return buffer
    }

    @Test
    fun canonicalCheckValue() {
        // The standard CRC-32 check value (ISO 3309 / zlib).
        assertEquals(0xCBF43926u, bufferOf("123456789").crc32())
    }

    @Test
    fun emptyRangeIsZero() {
        assertEquals(0u, bufferOf("").crc32())
    }

    @Test
    fun singleByte() {
        assertEquals(0xE8B7BE43u, bufferOf("a").crc32())
    }

    @Test
    fun sentence() {
        assertEquals(0x414FA339u, bufferOf("The quick brown fox jumps over the lazy dog").crc32())
    }

    @Test
    fun byteOrderIndependent() {
        // The bulk 8-byte read has a per-byte-order branch; the checksum must be identical either way.
        // 13 bytes exercises one bulk word + a 5-byte tail.
        val text = "123456789ABCD"
        val be = BufferFactory.Default.allocate(text.length.bytes, ByteOrder.BIG_ENDIAN)
        be.writeText(text)
        be.resetForRead()
        val le = BufferFactory.Default.allocate(text.length.bytes, ByteOrder.LITTLE_ENDIAN)
        le.writeText(text)
        le.resetForRead()
        assertEquals(be.crc32(), le.crc32())
    }

    @Test
    fun subRangeMatchesWholeOfThatSlice() {
        // crc32(offset,length) over the middle "456" equals crc32() of just "456".
        val whole = bufferOf("123456789")
        assertEquals(bufferOf("456").crc32(), whole.crc32(3, 3))
    }

    @Test
    fun doesNotDisturbPosition() {
        val b = bufferOf("123456789")
        b.position(4)
        b.crc32(0, 9)
        assertEquals(4, b.position())
    }

    /** The bit-at-a-time definition of the checksum, which shares nothing with the tables. */
    private fun definition(
        bytes: ByteArray,
        from: Int,
        length: Int,
    ): UInt {
        var crc = -1
        for (n in from until from + length) {
            crc = crc xor (bytes[n].toInt() and 0xFF)
            repeat(8) { crc = if (crc and 1 != 0) (crc ushr 1) xor 0xEDB88320.toInt() else crc ushr 1 }
        }
        return crc.inv().toUInt()
    }

    @Test
    fun everyLengthAndStartEqualsTheDefinition() {
        val bytes = ByteArray(90) { (it * 37 + 11).toByte() }
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val b = BufferFactory.managed().allocate(bytes.size.bytes, order)
            b.writeBytes(bytes, 0, bytes.size)
            b.resetForRead()
            for (from in 0..9) {
                for (length in 0..(bytes.size - from)) {
                    assertEquals(definition(bytes, from, length), b.crc32(from, length), "$order from=$from length=$length")
                }
            }
        }
    }
}
