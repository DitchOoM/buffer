package com.ditchoom.buffer

import com.ditchoom.buffer.pool.StateSlab
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The slab behind Kotlin/Native's pooled-handle state: a retired slot reads as freed, however often its index is handed out again. */
class StateSlabTests {
    private val slab = StateSlab()

    @Test
    fun aSlotHoldsItsStateAndChangesItByCompareAndSet() {
        val slot = slab.alloc(1)
        assertEquals(1, slab.load(slot))
        assertTrue(slab.cas(slot, 1, 2))
        assertFalse(slab.cas(slot, 1, 3), "a stale expectation loses")
        slab.store(slot, 5)
        assertEquals(5, slab.load(slot))
    }

    @Test
    fun aRetiredSlotReadsFreedAndRefusesEveryWrite() {
        val slot = slab.alloc(3)
        slab.retire(slot)
        assertEquals(StateSlab.STALE, slab.load(slot))
        assertFalse(slab.cas(slot, 3, 4))
        slab.store(slot, 9)
        assertEquals(StateSlab.STALE, slab.load(slot))
    }

    /** The forced interleaving of the red case: a handle used after its slot went to another handle must not touch that handle's word. */
    @Test
    fun aStaleHandleCannotClobberTheHandleThatReusedItsIndex() {
        val first = slab.alloc(1)
        slab.retire(first)
        val second = slab.alloc(1) // the stack is LIFO: the same index, the next generation
        assertEquals(first ushr 32, second ushr 32, "the index was reused")
        assertNotEquals(first, second)
        assertFalse(slab.cas(first, 1, 7), "the stale handle's compare-and-set must fail")
        slab.store(first, 8)
        assertEquals(1, slab.load(second), "the new owner's word is untouched")
        assertEquals(StateSlab.STALE, slab.load(first))
        assertTrue(slab.cas(second, 1, 2))
    }

    @Test
    fun slotsAreDistinctWhileInUseAndGrowPastOneChunk() {
        val slots = List(2500) { slab.alloc(it + 1) }
        assertEquals(slots.size, slots.map { it ushr 32 }.toSet().size, "one index per live slot")
        slots.forEachIndexed { n, slot -> assertEquals(n + 1, slab.load(slot)) }
        assertEquals(slots.size, slab.inUse())
        slots.forEach(slab::retire)
        assertEquals(0, slab.inUse())
    }
}
