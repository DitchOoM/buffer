package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A size that rounds up past an Int is out of memory like any other that is too large, and moves nothing in the pool. */
class LinearMemorySizeTest {
    @Test
    fun aSizeThatRoundsUpPastAnIntIsOutOfMemory() {
        val before = LinearMemoryAllocator.allocateOffset(8)
        LinearMemoryAllocator.free(before, 8)
        for (size in listOf(Int.MAX_VALUE, Int.MAX_VALUE - 6)) {
            assertFailsWith<OutOfMemoryError>("$size") { LinearMemoryAllocator.allocateOffset(size) }
        }
        val after = LinearMemoryAllocator.allocateOffset(8)
        LinearMemoryAllocator.free(after, 8)
        assertEquals(before, after)
    }
}
