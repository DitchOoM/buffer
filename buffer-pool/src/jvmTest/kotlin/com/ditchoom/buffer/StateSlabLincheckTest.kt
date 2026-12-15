package com.ditchoom.buffer

import com.ditchoom.buffer.pool.StateSlab
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import kotlin.test.Test

/**
 * Two threads each take a slot, change its state, retire it, and then probe the retired slot. Whatever the interleaving, no slot is
 * handed to both threads at once (the compare-and-set would fail), and a retired slot reads as freed and refuses writes even when
 * the other thread already has its index. Every operation returns true sequentially.
 */
class StateSlabLincheckTest {
    private val slab = StateSlab(chunkBits = 1) // two slots a chunk: the model checker explores growth too

    @Operation
    fun cycle(): Boolean {
        val slot = slab.alloc(1)
        val owned = slab.cas(slot, 1, 2) && slab.load(slot) == 2
        slab.retire(slot)
        val stale = slab.load(slot) == StateSlab.STALE && !slab.cas(slot, 2, 3)
        slab.store(slot, 9)
        return owned && stale && slab.load(slot) == StateSlab.STALE
    }

    @Test
    fun noSlotIsSharedAndARetiredOneStaysRetired() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(2)
            .iterations(40)
            .invocationsPerIteration(2_000)
            .check(this::class)
    }
}
