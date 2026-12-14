@file:OptIn(InternalBufferApi::class, ExperimentalAtomicApi::class)

package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmInline

/**
 * Bytes in one or more runs, in order, held by one owner. One Long: making, passing and closing it allocate nothing.
 *
 * Made by [ChainedWriteBuffer.seal] (and, inside the library, by a transport's read or by [share]). Given away to a
 * transport or a stream processor (which then closes it), or ended by [close]. Any use after it was given away or
 * closed throws [SegmentsGone].
 *
 * **One owner.** A handle is used by one thread at a time; the exceptions are [close], which any number of threads may
 * race (the runs go back once), and a stale copy of a handle, which is refused (never read) whenever it is used. A run
 * lent by [forEachRun] is valid only inside its call.
 */
@JvmInline
value class ByteSegments
    @PublishedApi
    internal constructor(
        @PublishedApi internal val handle: Long,
    ) {
        /** All the bytes, across runs. */
        val size: ByteCount get() = segmentsSize(handle).bytes

        /**
         * Lends each run's bytes in order: [ReadBuffer.remaining] is the run's length, and the view is valid only
         * inside its call. Allocates nothing for bytes this handle alone holds; a run shared with another handle
         * ([share]) is lent as a fresh slice, because the other owner may be reading the same memory.
         */
        inline fun forEachRun(block: (ReadBuffer) -> Unit) {
            val runs = segmentsRunCount(handle)
            var i = 0
            while (i < runs) {
                block(segmentsRunView(handle, i))
                i++
            }
        }

        /**
         * A second owner of the same bytes: one more reference per run, nothing copied. Both handles are closed or
         * given away; the memory goes back when the last of them does.
         */
        fun share(): ByteSegments = ByteSegments(SegmentTable.share(handle))

        /**
         * Gives the runs back. A second close of the same handle does nothing; any other use after it throws
         * [SegmentsGone].
         */
        fun close() {
            SegmentTable.close(handle)
        }

        /**
         * Ends this handle and returns a new one over the same runs, for a receiver that takes them over (a transport's
         * send, a stream processor's append). This handle's generation is dead at the call, before the receiver does
         * anything with the bytes, so a later use of it throws [SegmentsGone].
         */
        @InternalBufferApi
        fun giveAway(): ByteSegments = ByteSegments(SegmentTable.giveAway(handle))
    }

/** The [ByteSegments] a handle names, for the library's own modules (a codec, a transport). Not for apps. */
@InternalBufferApi
fun byteSegmentsOf(handle: Long): ByteSegments = ByteSegments(handle)

/** The raw handle of [segments]: slot and generation in one Long. */
@InternalBufferApi
fun handleOf(segments: ByteSegments): Long = segments.handle

/** A [ByteSegments] handle used after it was closed or given away. Deterministic: the handle's generation no longer matches. */
class SegmentsGone internal constructor() : IllegalStateException("the byte segments were closed or given away")

/**
 * Handles that are open right now (made and not yet closed). A test asserts it is the same before and after, like an
 * open-lease count: a leaked handle keeps its runs out of the pool.
 */
@InternalBufferApi
fun openSegmentCount(): Int = SegmentTable.open.load()

@PublishedApi
internal fun segmentsSize(handle: Long): Int = SegmentTable.sizeOf(handle)

@PublishedApi
internal fun segmentsRunCount(handle: Long): Int = SegmentTable.runCount(handle)

@PublishedApi
internal fun segmentsRunView(
    handle: Long,
    run: Int,
): ReadBuffer = SegmentTable.runView(handle, run)

/** How many runs the handle holds (a merged span is one run). For callers that size an iovec array. */
@InternalBufferApi
fun ByteSegments.runCountOf(): Int = SegmentTable.runCount(handle)

// ====================================================================================================================
// What a run's memory goes back to
// ====================================================================================================================

/** Where a link's memory goes when its last reference drops. */
internal sealed class RunKind {
    /** A link taken from [pool]; it goes back with [BufferPool.release]. */
    class Pooled(
        val pool: BufferPool,
    ) : RunKind()

    /** A slice of a receive chunk; releasing it drops the chunk's hold ([ReadBuffer] is freed) and then pays [credit]. */
    class Kept(
        val credit: KeptCredit,
    ) : RunKind()

    /** Memory somebody else owns (a view of a caller's buffer, an NW region, a Node buffer): [release] drops the reference. */
    class Foreign(
        val release: ForeignRelease,
    ) : RunKind()
}

/** Paid once, when a kept run's last reference drops. */
internal fun interface KeptCredit {
    fun paid()
}

/** Drops the reference a foreign run holds on its memory, once. */
internal fun interface ForeignRelease {
    fun release(buffer: ReadBuffer)
}

/** The release of a view whose memory is a reference count: `freeNativeMemory` drops it (a no-op unless pooled). */
internal val DropReference: RunKind = RunKind.Foreign { (it as? PlatformBuffer)?.freeNativeMemory() }

// ====================================================================================================================
// Tables
// ====================================================================================================================

internal interface FreeNode {
    val index: Int
    var next: Int
}

/**
 * A growable table of nodes with a lock-free free stack over their indices. A stamped head (every successful CAS bumps
 * the stamp) makes a stale pop fail, so a node popped, reused and pushed again cannot corrupt the stack (the ABA of a
 * reused node), as in [BufferSlots] and the io pool.
 */
internal class FreeList<T : FreeNode>(
    private val chunkBits: Int,
    private val make: (Int) -> T,
) {
    private val chunks = AtomicReference<Array<Array<Any?>>>(emptyArray())
    private val head = AtomicLong(pack(0, NIL))

    @Suppress("UNCHECKED_CAST")
    fun get(index: Int): T = chunks.load()[index ushr chunkBits][index and ((1 shl chunkBits) - 1)] as T

    /** A node nobody else holds. Grows the table, a chunk at a time, only when every node is out. */
    fun pop(): T {
        while (true) {
            val seen = head.load()
            val top = (seen and LOW).toInt()
            if (top == NIL) {
                grow()
                continue
            }
            val node = get(top)
            if (head.compareAndSet(seen, pack(stamp(seen) + 1, node.next))) return node
        }
    }

    fun push(node: T) {
        while (true) {
            val seen = head.load()
            node.next = (seen and LOW).toInt()
            if (head.compareAndSet(seen, pack(stamp(seen) + 1, node.index))) return
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun grow() {
        val seen = chunks.load()
        val size = 1 shl chunkBits
        val base = seen.size shl chunkBits
        val chunk = arrayOfNulls<Any?>(size)
        for (k in 0 until size) chunk[k] = make(base + k)
        val grown = Array(seen.size + 1) { if (it < seen.size) seen[it] else chunk }
        if (!chunks.compareAndSet(seen, grown)) return // another thread grew first: take its nodes
        for (k in size - 1 downTo 0) push(chunk[k] as T)
    }

    private fun stamp(word: Long): Int = (word ushr Int.SIZE_BITS).toInt()

    private fun pack(
        stamp: Int,
        top: Int,
    ): Long = (stamp.toLong() shl Int.SIZE_BITS) or (top.toLong() and LOW)

    private companion object {
        const val NIL = -1
        const val LOW = 0xFFFF_FFFFL
    }
}

/**
 * One memory link: a buffer, what it goes back to, and how many handles hold it. Reused, so sealing allocates nothing.
 */
internal class SegLink(
    override val index: Int,
) : FreeNode {
    override var next: Int = -1
    val refs = AtomicInt(0)
    var buffer: ReadBuffer = NoBuffer
    var kind: RunKind = DropReference

    /** The link's limit when it was sealed: restored before a slice, so every run's end is inside it. */
    var cap: Int = 0
}

/**
 * A handle's slot: its state word, and the runs the handle holds.
 *
 * The state word is `generation shl 1 or open`. Open(g) is a live handle of generation g. A close moves Open(g) to the
 * free state of g+1 by one compare-and-set; the next owner opens it as generation g+1. A give-away moves Open(g) to
 * Open(g+1). So the number only goes up, a handle names one generation, and a stale handle never matches again.
 */
internal class SegSlot(
    override val index: Int,
) : FreeNode {
    override var next: Int = -1
    val state = AtomicLong(freeState(1)) // generation 0 is never opened: a zero handle is never valid

    var size = 0
    var linkCount = 0
    var runCount = 0
    var linkIds = IntArray(INITIAL)
    var runLink = IntArray(INITIAL)
    var runStart = IntArray(INITIAL)
    var runEnd = IntArray(INITIAL)

    /** Adds [buffer] as a link of this handle (one reference), and returns its id. */
    fun link(
        buffer: ReadBuffer,
        kind: RunKind,
    ): Int {
        val link = SegmentTable.links.pop()
        link.buffer = buffer
        link.kind = kind
        link.cap = buffer.limit()
        link.refs.store(1)
        if (linkCount == linkIds.size) linkIds = linkIds.copyOf(linkCount * 2)
        linkIds[linkCount++] = link.index
        return link.index
    }

    /** Adds the bytes `[start, end)` of link [id] as the next run. Empty runs are not kept. */
    fun run(
        id: Int,
        start: Int,
        end: Int,
    ) {
        if (end == start) return
        if (runCount == runLink.size) {
            val grown = runCount * 2
            runLink = runLink.copyOf(grown)
            runStart = runStart.copyOf(grown)
            runEnd = runEnd.copyOf(grown)
        }
        runLink[runCount] = id
        runStart[runCount] = start
        runEnd[runCount] = end
        runCount++
        size += end - start
    }

    fun reset() {
        size = 0
        linkCount = 0
        runCount = 0
    }

    private companion object {
        const val INITIAL = 4
    }
}

private fun openState(generation: Long): Long = ((generation and GENERATION_MASK) shl 1) or 1L

private fun freeState(generation: Long): Long = (generation and GENERATION_MASK) shl 1

private const val GENERATION_BITS = 36
private const val GENERATION_MASK = (1L shl GENERATION_BITS) - 1

/** The empty buffer a link points at while it is free, so a link has a buffer and no null. */
private val NoBuffer: ReadBuffer = BufferFactory.managed().allocate(0.bytes)

/**
 * Every [ByteSegments] handle and every link, process-wide. A handle is `slot shl 36 or generation`: 27 bits of slot and
 * 36 of generation, so it stays a non-negative Long. A handle is stale when the slot's state is no longer Open of its
 * generation; every use checks that before reading anything the slot holds.
 */
internal object SegmentTable {
    val slots = FreeList(SLOT_CHUNK_BITS) { SegSlot(it) }
    val links = FreeList(LINK_CHUNK_BITS) { SegLink(it) }
    val open = AtomicInt(0)

    /** Opens an empty handle for a builder to fill: [SegSlot.link] and [SegSlot.run], then it is a [ByteSegments]. */
    fun begin(): Long {
        val slot = slots.pop()
        slot.reset()
        val generation = slot.state.load() ushr 1
        open.fetchAndAdd(1)
        // Publish last: the state store is the release that makes the fields above visible to a reader of the handle.
        slot.state.store(openState(generation))
        return (slot.index.toLong() shl GENERATION_BITS) or generation
    }

    fun slotOf(handle: Long): SegSlot = slots.get((handle ushr GENERATION_BITS).toInt())

    /** The slot of [handle], or [SegmentsGone] when [handle] is not its current generation. */
    private fun live(handle: Long): SegSlot {
        val slot = slotOf(handle)
        if (slot.state.load() != openState(handle)) throw SegmentsGone()
        return slot
    }

    fun sizeOf(handle: Long): Int {
        val slot = live(handle)
        val size = slot.size
        // A second look: if the slot was closed and reused while it was read, the number may be the new owner's.
        if (slot.state.load() != openState(handle)) throw SegmentsGone()
        return size
    }

    fun runCount(handle: Long): Int = live(handle).runCount

    fun runStartOf(
        handle: Long,
        run: Int,
    ): Int = live(handle).runStart[run]

    fun runLengthOf(
        handle: Long,
        run: Int,
    ): Int = live(handle).let { it.runEnd[run] - it.runStart[run] }

    fun runView(
        handle: Long,
        run: Int,
    ): ReadBuffer {
        val slot = live(handle)
        val link = links.get(slot.runLink[run])
        val start = slot.runStart[run]
        val end = slot.runEnd[run]
        val buffer = link.buffer
        return if (link.refs.load() == 1) {
            // Held by this handle alone: re-point the link itself, as the chain's own hand-out did. Nothing allocated.
            buffer.setLimit(link.cap)
            buffer.position(start)
            buffer.setLimit(end)
            buffer
        } else {
            // Another handle holds it, possibly reading it now: leave its cursor alone and lend a slice.
            buffer.slice(start, end - start)
        }
    }

    /** Whether run [run] of [handle] is a pooled run of the io pool. */
    fun ioRun(
        handle: Long,
        run: Int,
    ): IoRun? {
        val slot = live(handle)
        val link = links.get(slot.runLink[run])
        return if (link.kind is RunKind.Pooled) link.buffer as? IoRun else null
    }

    fun share(handle: Long): Long {
        val source = live(handle)
        val copy = begin()
        val target = slotOf(copy)
        for (i in 0 until source.linkCount) {
            val id = source.linkIds[i]
            val link = links.get(id)
            // A run lent in place left its limit short; a slice of it needs the whole link. Only this handle holds it yet.
            if (link.refs.load() == 1) link.buffer.setLimit(link.cap)
            link.refs.fetchAndAdd(1)
            if (target.linkCount == target.linkIds.size) target.linkIds = target.linkIds.copyOf(target.linkCount * 2)
            target.linkIds[target.linkCount++] = id
        }
        for (i in 0 until source.runCount) target.run(source.runLink[i], source.runStart[i], source.runEnd[i])
        if (slotState(source) != openState(handle)) {
            // Closed under us (a misuse: two threads on one handle). Undo and refuse.
            close(copy)
            throw SegmentsGone()
        }
        return copy
    }

    private fun slotState(slot: SegSlot): Long = slot.state.load()

    fun giveAway(handle: Long): Long {
        val slot = slotOf(handle)
        val generation = handle and GENERATION_MASK
        if (!slot.state.compareAndSet(openState(generation), openState(generation + 1))) throw SegmentsGone()
        return (slot.index.toLong() shl GENERATION_BITS) or ((generation + 1) and GENERATION_MASK)
    }

    fun close(handle: Long) {
        val slot = slotOf(handle)
        val generation = handle and GENERATION_MASK
        if (!slot.state.compareAndSet(openState(generation), freeState(generation + 1))) return
        open.fetchAndAdd(-1)
        // Ours alone from here: nobody else can reach the slot's fields until it is pushed back.
        val count = slot.linkCount
        val ids = slot.linkIds
        for (i in 0 until count) if (ids[i] != RELEASED) releaseLink(ids[i])
        slots.push(slot)
    }

    /**
     * The reader of [handle] has passed run [run] and every run before it: gives back the run's link unless a later
     * run of this handle still reads it. The last run closes the handle. Runs are passed in order, once each; a link
     * given back here is not given back again by [close].
     */
    fun releasePassed(
        handle: Long,
        run: Int,
    ) {
        val slot = live(handle)
        if (run == slot.runCount - 1) {
            close(handle)
            return
        }
        val id = slot.runLink[run]
        for (later in run + 1 until slot.runCount) if (slot.runLink[later] == id) return
        for (i in 0 until slot.linkCount) {
            if (slot.linkIds[i] == id) {
                slot.linkIds[i] = RELEASED
                releaseLink(id)
                return
            }
        }
    }

    /**
     * Bytes `[from, from + length)` of run [run], as a buffer that holds the run's link until it is freed
     * ([PlatformBuffer.freeNativeMemory], once). It stays valid after the handle passed the run or closed.
     */
    fun retainedSlice(
        handle: Long,
        run: Int,
        from: Int,
        length: Int,
    ): PlatformBuffer {
        val slot = live(handle)
        val id = slot.runLink[run]
        val link = links.get(id)
        val buffer = link.buffer
        // A run lent in place left its limit short; a slice needs the whole link (only this handle holds it if refs is 1).
        if (link.refs.load() == 1) buffer.setLimit(link.cap)
        val inner = buffer.slice(slot.runStart[run] + from, length) as PlatformBuffer
        link.refs.fetchAndAdd(1)
        return if (buffer.isPooledChunk()) PooledRunSlice(inner, id) else RunSlice(inner, id)
    }

    /** Drops one reference of link [id], which a [RunSlice] held. */
    fun dropRetained(id: Int) = releaseLink(id)

    private fun releaseLink(id: Int) {
        val link = links.get(id)
        if (link.refs.fetchAndAdd(-1) != 1) return
        val buffer = link.buffer
        val kind = link.kind
        link.buffer = NoBuffer
        links.push(link)
        when (kind) {
            is RunKind.Pooled -> kind.pool.release(buffer as PlatformBuffer)
            is RunKind.Foreign -> kind.release.release(buffer)
            is RunKind.Kept -> {
                (buffer as? PlatformBuffer)?.freeNativeMemory()
                kind.credit.paid()
            }
        }
    }

    /** A link id in a slot's list that [releasePassed] already gave back. */
    private const val RELEASED = -1

    private const val SLOT_CHUNK_BITS = 6
    private const val LINK_CHUNK_BITS = 7
}
