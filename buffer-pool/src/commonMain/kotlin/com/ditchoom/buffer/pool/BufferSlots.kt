package com.ditchoom.buffer.pool

import com.ditchoom.buffer.PlatformBuffer
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Lock-free, allocation-free bucketed stacks over a fixed set of slots, one slot per cached buffer.
 *
 * Every slot is on exactly one stack at a time: a bucket's stack (holding a cached buffer), a
 * bucket's spare stack (empty, last used by that bucket), or the never-used stack. [offer] moves an
 * empty slot onto a bucket and [take] moves it to that bucket's spares, so the slot count is the
 * cap. Slots and their links are preallocated, so neither operation allocates — unlike a Treiber
 * stack of fresh nodes, which allocated one per [offer].
 *
 * ## Why spares per bucket
 *
 * A single shared stack of empty slots made every [offer] and [take] in the pool contend on one
 * head, and its pop reads the top slot's link (often written by another thread) inside the CAS
 * window: 20-30% below the node stack at 8 threads. With spares per bucket, steady-state churn
 * touches only its own bucket's two heads. [offer] falls back to the never-used slots, then to
 * other buckets' spares, so the cap stays exact.
 *
 * ## ABA
 *
 * Reusing slots brings back the ABA problem a garbage-collected node stack avoids: a popper reads
 * head `a` and its link `b`, stalls, and meanwhile `a` and `b` are popped and `a` is pushed back
 * with a different link; a CAS on the index alone would then install the stale `b`, which may
 * already belong to another stack. Each head therefore packs a 32-bit stamp with the top slot, and
 * every successful CAS bumps the stamp — so a CAS from a stale observation fails even if the same
 * slot is back on top. A stale link read is harmless: it is used only in a CAS that then fails.
 * The stamp wraps after 2^32 successful operations on one head between a popper's read and its
 * CAS, which is the standard bound for a stamped stack.
 *
 * ## Counts without a counter
 *
 * A shared size counter would add an atomic read-modify-write to every [offer] and [take] for
 * statistics nobody reads on the hot path. [cachedCount] instead walks the bucket stacks, and [peakCount]
 * follows from the never-used stack: it hands out 0, 1, 2, … in order and only once every spare
 * is gone, so when slot k is first used, all k lower slots are in use too.
 *
 * Between [take]'s two steps the slot is on no stack, so a concurrent [offer] may refuse. That
 * errs toward caching less, never more than the slot count.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class BufferSlots(
    slotCount: Int,
    bucketCount: Int,
) {
    private val slots = Array(slotCount) { slot -> Slot(next = if (slot + 1 < slotCount) slot + 1 else NO_SLOT) }

    private val neverUsed = AtomicLong(packHead(stamp = 0, top = if (slotCount > 0) 0 else NO_SLOT))

    private val buckets = Array(bucketCount) { AtomicLong(EMPTY_HEAD) }

    private val spares = Array(bucketCount) { AtomicLong(EMPTY_HEAD) }

    /** One past the highest slot ever used; written only the first time each slot is used. */
    private val highWater = AtomicInt(0)

    /** Caches [item] on [bucket]'s stack, or returns false when every slot is taken. */
    fun offer(
        bucket: Int,
        item: PlatformBuffer,
    ): Boolean {
        val slot = emptySlotFor(bucket)
        if (slot == NO_SLOT) return false
        slots[slot].item = item
        push(buckets[bucket], slot)
        return true
    }

    /** Removes the most recently offered item on [bucket]'s stack, or null when that stack is empty. */
    fun take(bucket: Int): PlatformBuffer? {
        val slot = pop(buckets[bucket])
        if (slot == NO_SLOT) return null
        val held = slots[slot]
        val item = held.item!!
        // With the raw-release checks on, a taken slot forgets its buffer so [holds] cannot find a
        // buffer that is out with a holder; off, the clear is skipped (~3% single-threaded).
        if (rawPoolChecks) held.item = null
        push(spares[bucket], slot)
        return item
    }

    /**
     * Whether [item] is cached on [bucket]'s stack, by identity: the raw-release double-release check.
     *
     * Never a false positive for a buffer its caller holds: [take] clears the slot before the buffer
     * leaves, and the holder's take (or the hand-off from it) happens before this walk. A walk racing
     * pops and pushes may miss a cached buffer; it is bounded by the slot count.
     */
    fun holds(
        bucket: Int,
        item: PlatformBuffer,
    ): Boolean {
        var slot = topOf(buckets[bucket].load())
        var steps = 0
        while (slot != NO_SLOT && steps < slots.size) {
            if (slots[slot].item === item) return true
            steps++
            slot = slots[slot].next
        }
        return false
    }

    /** An empty slot: this bucket's spare, else another bucket's, else one never used before. */
    private fun emptySlotFor(bucket: Int): Int {
        var slot = pop(spares[bucket])
        var other = 0
        while (slot == NO_SLOT && other < spares.size) slot = pop(spares[other++])
        if (slot == NO_SLOT) {
            slot = pop(neverUsed)
            if (slot != NO_SLOT) raiseHighWater(slot + 1)
        }
        return slot
    }

    /** Buffers cached right now; a snapshot that concurrent [offer]s and [take]s may already have changed. */
    fun cachedCount(): Int {
        var count = 0
        for (head in buckets) {
            var slot = topOf(head.load())
            // Bounded: a walk racing pops and pushes may follow a reused link.
            while (slot != NO_SLOT && count < slots.size) {
                count++
                slot = slots[slot].next
            }
        }
        return count
    }

    /** Bytes cached right now (capacities); a snapshot like [cachedCount]. */
    fun cachedBytes(): Long {
        var bytes = 0L
        var count = 0
        for (head in buckets) {
            var slot = topOf(head.load())
            while (slot != NO_SLOT && count < slots.size) {
                count++
                bytes += slots[slot].item?.capacity ?: 0
                slot = slots[slot].next
            }
        }
        return bytes
    }

    /** The most buffers ever cached at once (counting one still being taken). */
    fun peakCount(): Int = highWater.load()

    private fun raiseHighWater(reached: Int) {
        while (true) {
            val current = highWater.load()
            if (reached <= current || highWater.compareAndSet(current, reached)) return
        }
    }

    private fun push(
        head: AtomicLong,
        slot: Int,
    ) {
        while (true) {
            val seen = head.load()
            slots[slot].next = topOf(seen)
            if (head.compareAndSet(seen, packHead(stampOf(seen) + 1, slot))) return
        }
    }

    private fun pop(head: AtomicLong): Int {
        while (true) {
            val seen = head.load()
            val top = topOf(seen)
            if (top == NO_SLOT) return NO_SLOT
            if (head.compareAndSet(seen, packHead(stampOf(seen) + 1, slots[top].next))) return top
        }
    }

    /**
     * A cached buffer and the slot below it on whichever stack this slot is on, kept in one object
     * so a slot handed between threads moves one cache line, not one per array.
     *
     * Plain fields: every write happens before the head CAS that publishes the slot, and every read
     * follows a load of that head, so the stamped heads order them. A link read racing a reuse feeds
     * only a CAS that then fails; [item] is read only by the thread whose pop won the slot.
     *
     * [item] is null before first use. It is cleared when the buffer is taken only while the
     * raw-release checks are on: [offer] overwrites it before the slot is published again, and
     * clearing measured ~3% of single-threaded throughput. A spare slot thus still references the
     * last buffer it held — at most the cap's worth of references.
     */
    private class Slot(
        var next: Int,
    ) {
        var item: PlatformBuffer? = null
    }
}

/** The end of a stack. Never escapes [BufferSlots]: `offer` and `take` report it as false/null. */
private const val NO_SLOT = -1

private const val LOW_32_BITS = 0xFFFF_FFFFL

private const val EMPTY_HEAD: Long = NO_SLOT.toLong() and LOW_32_BITS

private fun packHead(
    stamp: Int,
    top: Int,
): Long = (stamp.toLong() shl Int.SIZE_BITS) or (top.toLong() and LOW_32_BITS)

private fun stampOf(head: Long): Int = (head ushr Int.SIZE_BITS).toInt()

private fun topOf(head: Long): Int = head.toInt()
