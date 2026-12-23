@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Names the memory kinds whose bulk functions run a byte (or a word through the interface) at a time on native, by counting
 * and not by timing: a [Counting] view hands the memory of its buffer to the library (it is a [BufferWrapper]) but takes the
 * library's own default body of every bulk function, and counts every read that goes through it. A function that reaches
 * the memory by address reads 0 times; one that falls back to the shared body reads once a word or once a byte, 8192 or 65536
 * times over this range. That is the whole guard: no hook in published code, and the same answer on a loaded machine.
 */
class NativeBulkDispatchTest {
    private val size = 64 * 1024

    // A real implementation reads zero times; the allowance covers the odd edge byte a platform may check.
    private val allowance = 16

    private class Counting(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner,
        BufferWrapper {
        var reads = 0

        override fun wrapped(): PlatformBuffer = inner

        override fun get(index: Int): Byte {
            reads++
            return inner.get(index)
        }

        override fun getUnchecked(index: Int): Byte {
            reads++
            return inner.getUnchecked(index)
        }

        override fun getLong(index: Int): Long {
            reads++
            return inner.getLong(index)
        }

        override fun getLongUnchecked(index: Int): Long {
            reads++
            return inner.getLongUnchecked(index)
        }

        // The library's own body, not the inner buffer's override: this is the path every implementer without an override takes.
        override fun contentEquals(other: ReadBuffer): Boolean = super<PlatformBuffer>.contentEquals(other)

        override fun mismatch(other: ReadBuffer): Int = super<PlatformBuffer>.mismatch(other)

        override fun indexOf(byte: Byte): Int = super<PlatformBuffer>.indexOf(byte)

        override fun fill(value: Byte): WriteBuffer = super<PlatformBuffer>.fill(value)

        override fun xorMask(
            mask: Int,
            maskOffset: Int,
        ) = super<PlatformBuffer>.xorMask(mask, maskOffset)
    }

    private fun filled(factory: BufferFactory): PlatformBuffer {
        val b = factory.allocate(size.bytes)
        for (i in 0 until size) b.writeByte((i % 100 + 1).toByte()) // ASCII 1..100, never 0xFE
        b.resetForRead()
        return b
    }

    private fun sliced(factory: BufferFactory): PlatformBuffer {
        val base = factory.allocate((size + 64).bytes)
        for (i in 0 until size + 64) base.writeByte(((i - 32) % 100 + 1).toByte())
        base.resetForRead()
        return base.slice(32, size) as PlatformBuffer
    }

    private fun kinds(): List<Pair<String, () -> PlatformBuffer>> =
        listOf(
            "Default" to { filled(BufferFactory.Default) },
            "managed" to { filled(BufferFactory.managed()) },
            "slice(Default)" to { sliced(BufferFactory.Default) },
            "slice(managed)" to { sliced(BufferFactory.managed()) },
        )

    private fun Counting.assertRaw(
        kind: String,
        fn: String,
    ) {
        assertTrue(
            reads <= allowance,
            "$kind: $fn read the memory $reads times through the interface over $size bytes; it must run over raw memory",
        )
        reads = 0
    }

    @Test
    fun everyKindRunsTheBulkFunctionsOverRawMemory() {
        for ((kind, make) in kinds()) {
            val a = Counting(make())
            val b = Counting(make())
            val c = Counting(make())
            assertTrue(a.contentEquals(b), kind)
            a.assertRaw(kind, "contentEquals")
            b.reads = 0
            assertEquals(-1, a.mismatch(b), kind)
            a.assertRaw(kind, "mismatch")
            b.reads = 0
            assertEquals(-1, a.indexOf(0xFE.toByte()), kind)
            a.assertRaw(kind, "indexOf(Byte)")
            assertTrue(a.regionEquals(0, b, 0, size), kind)
            a.assertRaw(kind, "regionEquals")
            b.reads = 0
            a.hashRange(0, size)
            a.assertRaw(kind, "hashRange")
            assertEquals(-1, a.indexOf(0x71727374), kind)
            a.assertRaw(kind, "indexOf(Int)")
            assertEquals(-1, a.indexOf(0x7172737475767778L), kind)
            a.assertRaw(kind, "indexOf(Long)")
            a.position(0)
            a.validateUtf8(0, size)
            a.assertRaw(kind, "validateUtf8")
            c.position(0)
            c.resetForWrite()
            c.fill(7)
            c.assertRaw(kind, "fill")
            c.position(0)
            c.setLimit(size)
            c.xorMask(0x01020304)
            c.assertRaw(kind, "xorMask")
        }
    }
}
