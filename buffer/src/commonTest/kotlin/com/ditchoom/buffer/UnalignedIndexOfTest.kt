@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The search for a Short, an Int or a Long that may start at any byte: the same answer as the start-by-start comparison, in both byte
 * orders, with many false starts (the value's first byte is everywhere), and reading the buffer a word a turn, not a byte a turn.
 */
class UnalignedIndexOfTest {
    /** Counts the reads that reach the memory through the interface; its own `indexOf` extensions are the library's. */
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

        override fun getShort(index: Int): Short {
            reads++
            return inner.getShort(index)
        }

        override fun getInt(index: Int): Int {
            reads++
            return inner.getInt(index)
        }

        override fun getLong(index: Int): Long {
            reads++
            return inner.getLong(index)
        }
    }

    private fun filled(
        size: Int,
        order: ByteOrder,
    ): PlatformBuffer {
        val b = BufferFactory.managed().allocate(size.bytes, order)
        for (i in 0 until size) b.writeByte((if (i % 3 == 0) 0x71 else i % 50 + 1).toByte())
        b.resetForRead()
        return b
    }

    @Test
    fun theAnswerIsTheStartByStartAnswer() {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val b = filled(200, order)
            for (start in listOf(0, 1, 3)) {
                for (length in listOf(0, 1, 3, 4, 7, 8, 9, 31, 100, 197 - start)) {
                    b.position(start)
                    b.setLimit(start + length)
                    for (at in 0..(length - 8).coerceAtLeast(0) step 5) {
                        if (length < 8) break
                        val long = b.getLong(start + at)
                        val int = b.getInt(start + at)
                        val short = b.getShort(start + at)
                        var wantLong = -1
                        var wantInt = -1
                        var wantShort = -1
                        for (i in 0..length - 8) if (wantLong < 0 && b.getLong(start + i) == long) wantLong = i
                        for (i in 0..length - 4) if (wantInt < 0 && b.getInt(start + i) == int) wantInt = i
                        for (i in 0..length - 2) if (wantShort < 0 && b.getShort(start + i) == short) wantShort = i
                        assertEquals(wantLong, b.indexOf(long), "$order long start=$start length=$length at=$at")
                        assertEquals(wantInt, b.indexOf(int), "$order int start=$start length=$length at=$at")
                        assertEquals(wantShort, b.indexOf(short), "$order short start=$start length=$length at=$at")
                    }
                    assertEquals(-1, b.indexOf(0x0102030405060708L), "$order absent long")
                    assertEquals(-1, b.indexOf(0x01020304), "$order absent int")
                }
            }
        }
    }

    @Test
    fun aSearchReadsAWordATurn() {
        val size = 64 * 1024
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val view = Counting(filled(size, order))
            // The first byte is nowhere in the data (every byte is 1..50 or 0x71): one pass of words, no false starts.
            val value = if (order == ByteOrder.BIG_ENDIAN) 0x7F727374 else 0x7473727F
            assertEquals(-1, view.indexOf(value))
            assertTrue(view.reads <= size / 8 + 16, "$order: ${view.reads} reads over $size bytes")
            view.reads = 0
            val long = if (order == ByteOrder.BIG_ENDIAN) 0x7F72737475767778L else 0x787776757473727FL
            assertEquals(-1, view.indexOf(long))
            assertTrue(view.reads <= size / 8 + 16, "$order: ${view.reads} reads over $size bytes")
        }
    }
}
