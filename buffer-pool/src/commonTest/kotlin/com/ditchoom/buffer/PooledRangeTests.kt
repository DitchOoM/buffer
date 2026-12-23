package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A pooled chunk larger than what was read into it: a read that takes a length ends at the limit. */
class PooledRangeTests {
    @Test
    fun readBytesEndsAtTheLimit() {
        val pool = BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 1, defaultBufferSize = 64.bytes)
        val chunk = pool.acquire(64.bytes)
        repeat(chunk.capacity) { chunk.writeByte(0x5E) }
        chunk.position(0)
        chunk.setLimit(4)
        for (length in listOf(5, 64, Int.MAX_VALUE)) {
            assertFailsWith<BufferUnderflowException>("readBytes($length) with 4 left") { (chunk as ReadBuffer).readBytes(length) }
            assertEquals(0 to 4, chunk.position() to chunk.limit())
        }
        assertEquals(4, (chunk as ReadBuffer).readBytes(4).remaining())
        pool.release(chunk)
    }
}
