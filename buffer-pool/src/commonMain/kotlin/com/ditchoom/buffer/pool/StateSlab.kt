@file:OptIn(ExperimentalAtomicApi::class)

package com.ditchoom.buffer.pool

import kotlin.concurrent.atomics.AtomicIntArray
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicLongArray
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Words of state for pooled handles, in public atomic arrays: a handle keeps a slot (an index and a generation) instead of an
 * `AtomicInt` object, so on Kotlin/Native a pooled acquire allocates the handle and nothing beside it, with no use of the
 * stdlib's internal field-level atomic.
 *
 * A word is the slot's generation in its high 32 bits and the handle's state in the low 32. A slot is handed out by [alloc]
 * at one generation; [retire] bumps it and returns the index to the free stack. A handle that is used after its slot was retired
 * (or retired and handed out again) sees a different generation and reads [STALE], which every user of the state treats as
 * freed with no references: the use-after-free guard survives the slot's reuse. A stale handle's store or compare-and-set
 * fails the same way, so it can never write into another handle's word.
 *
 * Free slots form a lock-free stack through [Chunk.next] with a stamped head (every successful CAS bumps the stamp), so a
 * pop that raced a pop and a push of the same slot fails instead of corrupting the stack.
 */
internal class StateSlab(
    private val chunkBits: Int = DEFAULT_CHUNK_BITS,
) {
    private val chunkSize = 1 shl chunkBits
    private val mask = chunkSize - 1

    private inner class Chunk {
        val words = AtomicLongArray(chunkSize)
        val next = AtomicIntArray(chunkSize)
    }

    private val chunks = AtomicReference<Array<Chunk>>(emptyArray())
    private val head = AtomicLong(pack(0, NIL))

    /** A slot holding [initial], as `index shl 32 or generation`. Owned by the caller until [retire]. */
    fun alloc(initial: Int): Long {
        while (true) {
            val seen = head.load()
            val top = (seen and LOW).toInt()
            if (top == NIL) {
                grow()
                continue
            }
            val chunk = chunkOf(top)
            val following = chunk.next.loadAt(top and mask)
            if (head.compareAndSet(seen, pack(stamp(seen) + 1, following))) {
                // Ours alone until it is retired: a plain store of the next generation.
                val generation = (chunk.words.loadAt(top and mask) ushr Int.SIZE_BITS).toInt() + 1
                chunk.words.storeAt(top and mask, word(generation, initial))
                return (top.toLong() shl Int.SIZE_BITS) or (generation.toLong() and LOW)
            }
        }
    }

    /** The state of [slot], or [STALE] when the slot was retired. */
    fun load(slot: Long): Int {
        val w = chunkOf(indexOf(slot)).words.loadAt(indexOf(slot) and mask)
        return if ((w ushr Int.SIZE_BITS).toInt() == generationOf(slot)) w.toInt() else STALE
    }

    /** Sets the state to [value] unless the slot was retired; the owner's write. */
    fun store(
        slot: Long,
        value: Int,
    ) {
        val words = chunkOf(indexOf(slot)).words
        val at = indexOf(slot) and mask
        while (true) {
            val w = words.loadAt(at)
            if ((w ushr Int.SIZE_BITS).toInt() != generationOf(slot)) return
            if (words.compareAndSetAt(at, w, word(generationOf(slot), value))) return
        }
    }

    /** Sets the state to [value] if it is [expected] and the slot was not retired. */
    fun cas(
        slot: Long,
        expected: Int,
        value: Int,
    ): Boolean {
        val generation = generationOf(slot)
        return chunkOf(indexOf(slot)).words.compareAndSetAt(indexOf(slot) and mask, word(generation, expected), word(generation, value))
    }

    /** Ends the slot's use: every handle that holds it now reads [STALE]; the index is reusable. Once per slot. */
    fun retire(slot: Long) {
        val index = indexOf(slot)
        val chunk = chunkOf(index)
        // A stale generation (the next one), so a late user of this slot's handle fails before the index is handed out again.
        chunk.words.storeAt(index and mask, word(generationOf(slot) + 1, 0))
        while (true) {
            val seen = head.load()
            chunk.next.storeAt(index and mask, (seen and LOW).toInt())
            if (head.compareAndSet(seen, pack(stamp(seen) + 1, index))) return
        }
    }

    /** Slots handed out and not retired. For tests, while nothing else uses the slab. */
    fun inUse(): Int {
        var free = 0
        var at = (head.load() and LOW).toInt()
        while (at != NIL) {
            free++
            at = chunkOf(at).next.loadAt(at and mask)
        }
        return (chunks.load().size shl chunkBits) - free
    }

    private fun chunkOf(index: Int): Chunk = chunks.load()[index ushr chunkBits]

    private fun grow() {
        val seen = chunks.load()
        val chunk = Chunk()
        val grown = Array(seen.size + 1) { if (it < seen.size) seen[it] else chunk }
        if (!chunks.compareAndSet(seen, grown)) return // another thread grew first: take its slots
        val base = seen.size shl chunkBits
        for (k in chunkSize - 1 downTo 0) {
            while (true) {
                val h = head.load()
                chunk.next.storeAt(k, (h and LOW).toInt())
                if (head.compareAndSet(h, pack(stamp(h) + 1, base + k))) break
            }
        }
    }

    private fun stamp(h: Long): Int = (h ushr Int.SIZE_BITS).toInt()

    private fun pack(
        stamp: Int,
        top: Int,
    ): Long = (stamp.toLong() shl Int.SIZE_BITS) or (top.toLong() and LOW)

    private fun word(
        generation: Int,
        state: Int,
    ): Long = (generation.toLong() shl Int.SIZE_BITS) or (state.toLong() and LOW)

    private fun indexOf(slot: Long): Int = (slot ushr Int.SIZE_BITS).toInt()

    private fun generationOf(slot: Long): Int = slot.toInt()

    companion object {
        /** What a handle reads when its slot was retired: freed (bit 30, as [PooledBuffer]) with no references. */
        const val STALE: Int = 1 shl 30

        private const val DEFAULT_CHUNK_BITS = 10
        private const val NIL = -1
        private const val LOW = 0xFFFF_FFFFL

        /** The process-wide slab Kotlin/Native handles take their words from. */
        val shared = StateSlab()
    }
}
