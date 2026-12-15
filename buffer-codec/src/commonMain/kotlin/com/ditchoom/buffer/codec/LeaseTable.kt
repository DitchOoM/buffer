package com.ditchoom.buffer.codec

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.byteSegmentsOf
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * The slots behind [Encoded] and [Prepared]: a handle is a slot index plus the generation it was issued
 * under, so a handle is one `Long` and an encode allocates no handle object.
 *
 * A slot's state word is `generation << 2 | phase`. Taking a slot moves it from [RELEASED] to [HELD_BY_ENCODER]
 * under a new generation by one compare-and-set, and a close moves it back to [RELEASED] by another, so a slot is
 * never held twice and the pool return happens exactly once. A handle whose generation is not the slot's
 * current one is stale, and every use of it fails the same way a use after [Encoded.close] does.
 *
 * The generation is 32 bits: a stale handle could pass only after 2^32 reuses of its own slot.
 */
@OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)
internal class LeaseSlot(
    val index: Int,
) {
    val state = AtomicLong(LeaseTable.RELEASED.toLong())

    // Written by the encoder after it took the slot, read by whoever holds a handle of that generation.
    var segments: ByteSegments = byteSegmentsOf(0L)
    var size: Int = 0
    var linkCount: Int = 0
}

@OptIn(ExperimentalAtomicApi::class)
internal object LeaseTable {
    private val slots = AtomicReference<Array<LeaseSlot?>>(arrayOfNulls(INITIAL_SLOTS))
    private val hint = AtomicInt(0)

    /** Takes a free slot (growing the table only when every slot is held) for an encoder to fill; returns its handle. */
    fun take(): Long {
        while (true) {
            val table = slots.load()
            val size = table.size
            val start = hint.load()
            for (step in 0 until size) {
                val at = (start + step) % size
                val slot = table[at]
                if (slot == null) continue
                val current = slot.state.load()
                if (phaseOf(current) != RELEASED) continue
                val next = ((generationOf(current) + 1) shl PHASE_BITS) or HELD_BY_ENCODER.toLong()
                if (slot.state.compareAndSet(current, next)) return handleOf(slot.index, generationOf(next))
            }
            publishNewSlot(table)
        }
    }

    // A new slot is published free; the caller's next scan takes it (or another taker does, and the caller grows again).
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    private fun publishNewSlot(seen: Array<LeaseSlot?>) {
        var at = seen.indexOfFirst { it == null }
        val table = if (at < 0) seen.copyOf(seen.size * 2).also { at = seen.size } else seen.copyOf()
        table[at] = LeaseSlot(at)
        // A lost race is fine: the caller rescans and grows again if it still finds no free slot.
        val _ = slots.compareAndSet(seen, table)
    }

    fun slot(handle: Long): LeaseSlot = slots.load()[(handle ushr GENERATION_BITS).toInt()]!!

    fun isCurrent(
        state: Long,
        handle: Long,
    ): Boolean = phaseOf(state) != RELEASED && (generationOf(state) and GENERATION_MASK) == (handle and GENERATION_MASK)

    fun withPhase(
        state: Long,
        phase: Int,
    ): Long = (state and PHASE_MASK.inv()) or phase.toLong()

    fun hintFree(index: Int) = hint.store(index)

    fun phaseOf(state: Long): Int = (state and PHASE_MASK).toInt()

    fun generationOf(state: Long): Long = state ushr PHASE_BITS

    fun handleOf(
        index: Int,
        generation: Long,
    ): Long = (index.toLong() shl GENERATION_BITS) or (generation and GENERATION_MASK)

    const val HELD_BY_ENCODER = 0
    const val HELD_BY_CONSUMER = 1
    const val RELEASED = 2
    private const val PHASE_BITS = 2
    private const val PHASE_MASK = 3L
    private const val GENERATION_BITS = 32
    private const val GENERATION_MASK = (1L shl GENERATION_BITS) - 1
    private const val INITIAL_SLOTS = 16
}
