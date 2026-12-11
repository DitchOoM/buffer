package com.ditchoom.buffer.codec.wire

import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WireRuntimeTest {
    private fun bytes(vararg b: Int): ReadBuffer {
        val buf = BufferFactory.Default.allocate((maxOf(b.size, 1)).bytes)
        for (x in b) buf.writeByte(x.toByte())
        buf.resetForRead()
        buf.setLimit(b.size)
        return buf
    }

    private fun text(s: String): ReadBuffer {
        val raw = s.encodeToByteArray()
        return bytes(*IntArray(raw.size) { raw[it].toInt() and 0xFF })
    }

    @Test
    fun vbiReadsEveryWidthAndAsksForTheNextByte() {
        val one = Vbi.read(bytes(0x7F), 0, 1)
        assertEquals(127, one.value)
        assertEquals(1, one.length)
        val four = Vbi.read(bytes(0xFF, 0xFF, 0xFF, 0x7F), 0, 4)
        assertEquals(Vbi.MAX_VALUE, four.value)
        assertEquals(4, four.length)
        val short = Vbi.read(bytes(0x80, 0x80), 0, 2)
        assertTrue(!short.complete && !short.malformed)
        assertEquals(3, short.needed)
    }

    @Test
    fun vbiRefusesAFifthByteAndALongerFormThanNeeded() {
        assertTrue(Vbi.read(bytes(0x80, 0x80, 0x80, 0x80, 0x01), 0, 5).malformed)
        assertTrue(Vbi.read(bytes(0x80, 0x00), 0, 2).malformed)
        assertTrue(Vbi.read(bytes(0x00), 0, 1).complete)
    }

    @Test
    fun framePeekCarriesAHeaderOrANeed() {
        val header = FixedHeader.of(0x32, 300)
        assertEquals(3, header.typeNibble)
        assertEquals(2, header.flags)
        assertEquals(3, header.headerBytes)
        assertEquals(303, header.totalBytes)
        assertEquals(header, FramePeek.ready(header).fold({ it }, { error("need $it") }))
        assertEquals(5, FramePeek.needAtLeast(5).fold({ -1 }, { it }))
    }

    @Test
    fun textCheckReportsTheFirstEncodingProblemThenTheForbiddenPass() {
        val nul = 1L
        val wild = (1L shl '+'.code) or (1L shl '#'.code)
        assertTrue(WireText.check(text("a/b/ü"), 0, 6, nul, wild).passed)
        assertEquals('+', WireText.check(text("a+b"), 0, 3, nul, wild).fault.fold({ ' ' }, { it }))
        // the encoding pass wins over a forbidden character that comes first
        assertEquals('\u0000', WireText.check(bytes('+'.code, 0), 0, 2, nul, wild).fault.fold({ ' ' }, { it }))
        assertEquals(TextFault.IllFormed, WireText.check(bytes(0xED, 0xA0, 0x80), 0, 3, nul, wild).fault)
        assertEquals(TextFault.IllFormed, WireText.check(bytes(0xC3), 0, 1, nul, wild).fault)
    }

    @Test
    fun textSizeCountsUtf8AndRefusesInCharacterOrder() {
        val nul = 1L
        val wild = (1L shl '+'.code) or (1L shl '#'.code)
        assertEquals(9, WireText.size("a/ü/😀", nul, wild).bytes)
        assertEquals('+', WireText.size("+\u0000", nul, wild).fault.fold({ ' ' }, { it }))
        assertEquals(TextFault.IllFormed, WireText.size(Char(0xD800).toString(), nul, wild).fault)
    }

    @Test
    fun isPlainAgreesWithSizeAcrossWindowsAndCharWidths() {
        val wild = (1L shl '#'.code) or (1L shl '+'.code) or 1L
        val samples =
            listOf(
                "",
                "sensors/kitchen/temperature",
                "a".repeat(256),
                "a".repeat(257),
                "a".repeat(600),
                "a".repeat(300) + "#",
                "a".repeat(256) + "\u00e9",
                "a".repeat(255) + "\u4e16",
                "\u0000",
                "+",
                "caf\u00e9",
                "\uD83D\uDE00",
                "\u007f",
                "@[",
            )
        for (s in samples) {
            val size = WireText.size(s, 0L, wild)
            val expected = size.passed && size.bytes == s.length
            assertEquals(expected, WireText.isPlain(s, wild), "isPlain(${s.take(12)}..., length ${s.length})")
        }
        assertTrue(WireText.isPlain("a#b+c", 1L))
    }
}
