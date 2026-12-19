package com.ditchoom.buffer

import com.ditchoom.buffer.pool.counting
import kotlin.test.Test
import kotlin.test.assertEquals

class CountingBufferFactoryTest {
    @Test
    fun countsAllocations() {
        val counting = BufferFactory.Default.counting()
        assertEquals(0L, counting.allocationCount)
        counting.allocate(16.bytes)
        counting.allocate(64.bytes)
        counting.allocate(32.bytes)
        assertEquals(3L, counting.allocationCount)
        assertEquals(112.bytes, counting.allocatedBytes)
        assertEquals(64.bytes, counting.largestAllocationSize)
        assertEquals(0L, counting.wrapCount)
    }

    @Test
    fun countsWraps() {
        val counting = BufferFactory.Default.counting()
        counting.wrap(byteArrayOf(1, 2, 3))
        assertEquals(1L, counting.wrapCount)
        assertEquals(0L, counting.allocationCount)
        assertEquals(ByteCount.ZERO, counting.allocatedBytes)
    }

    @Test
    fun resetZeroesAllCounters() {
        val counting = BufferFactory.managed().counting()
        counting.allocate(128.bytes)
        counting.wrap(byteArrayOf(1))
        counting.reset()
        assertEquals(0L, counting.allocationCount)
        assertEquals(ByteCount.ZERO, counting.allocatedBytes)
        assertEquals(ByteCount.ZERO, counting.largestAllocationSize)
        assertEquals(0L, counting.wrapCount)
    }

    @Test
    fun producedBuffersComeFromTheDelegateUnchanged() {
        val counting = BufferFactory.managed().counting()
        val buffer = counting.allocate(8.bytes)
        buffer.writeLong(0x1122334455667788L)
        buffer.resetForRead()
        assertEquals(0x1122334455667788L, buffer.readLong())

        val wrapped = counting.wrap(byteArrayOf(7, 8, 9))
        assertEquals(7, wrapped.readByte())
    }

    @Test
    fun composesWithOtherDecorators() {
        val counting = BufferFactory.Default.counting()
        val limited = counting.withSizeLimit(1024.bytes)
        limited.allocate(512.bytes)
        assertEquals(1L, counting.allocationCount)
        assertEquals(512.bytes, counting.allocatedBytes)
    }
}
