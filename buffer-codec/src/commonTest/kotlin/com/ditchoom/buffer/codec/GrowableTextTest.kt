package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.TextOutcome
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.counting
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.utf8Size
import com.ditchoom.buffer.withPooling
import com.ditchoom.buffer.writeLengthPrefixedUtf8String
import com.ditchoom.buffer.writeString
import com.ditchoom.buffer.writeText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** Text through [GrowableWriteBuffer]: the bytes a platform buffer would hold, grown to only when they need it. */
class GrowableTextTest {
    private fun growable(
        factory: BufferFactory,
        size: Int,
    ) = GrowableWriteBuffer().apply { attach(factory, size) }

    private val texts =
        listOf(
            "",
            "a",
            "topic/a",
            "é世ü界",
            "😀🎉",
            "x".repeat(21),
            "x".repeat(62),
            "x".repeat(63),
            "世".repeat(21),
            "世".repeat(400),
            "😀".repeat(500),
        )

    private fun factories() =
        listOf(
            "default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "pooled" to BufferFactory.Default.withPooling(BufferPool()),
        )

    @Test
    fun textMatchesAPlatformBufferWhetherOrNotItMustGrow() {
        for ((name, factory) in factories()) {
            for (text in texts) {
                val g = growable(factory, 64)
                g.writeByte(7)
                assertSame(g, g.writeString(text), "$name: fluent result")
                g.writeText(text)
                g.writeText(text, Utf8.Strict)
                val size = text.utf8Size()
                assertEquals(1 + 3 * size, g.position(), "$name ${text.length}")
                val read = g.toReadBuffer()
                assertEquals(7, read.readByte())
                repeat(3) { assertEquals(text, read.readText(size)) }
                assertEquals(0, read.remaining())
                g.freeAndDetach()
            }
        }
    }

    @Test
    fun substitutionAndRejectionAreThePolicysNotTheWrappers() {
        val g = growable(BufferFactory.Default, 4)
        g.writeText(("a" + Char(0xD800) + "b"))
        assertEquals(5, g.position())
        assertFailsWith<MalformedTextException> { g.writeText(("a" + Char(0xD800)), Utf8.Strict) }
        assertEquals(TextOutcome.Malformed(1), g.writeText(("a" + Char(0xD800)), Utf8.Checked))
        assertEquals(5, g.position())
        assertEquals("a�b", g.toReadBuffer().readText(5))
        g.freeAndDetach()
    }

    @Test
    fun textIsGrownForItsWorstCaseNotForAMeasuredSize() {
        val counting = BufferFactory.managed().counting()
        val g = growable(counting, 64)
        g.writeText("x".repeat(8)) // 24 bytes at worst, 8 in fact: room for it
        assertEquals(1L, counting.allocationCount)
        g.writeText("y".repeat(30)) // 90 bytes at worst, 30 in fact, 22 left: grown once, for the worst case
        assertEquals(2L, counting.allocationCount)
        assertEquals(128.bytes, counting.largestAllocationSize)
        g.writeText("z".repeat(900)) // 2,700 bytes at worst
        assertEquals(4096.bytes, counting.largestAllocationSize)
        g.freeAndDetach()
    }

    @Test
    fun aLengthPrefixedStringPatchesItsPrefixAcrossGrowth() {
        val g = growable(BufferFactory.Default, 8)
        val text = "世界".repeat(300)
        g.writeLengthPrefixedUtf8String(text)
        val read = g.toReadBuffer()
        assertEquals(1800, read.readShort().toInt())
        assertEquals(text, read.readText(1800))
        g.freeAndDetach()
    }
}
