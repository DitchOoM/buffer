@file:Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops a counter's previous value on purpose
@file:OptIn(InternalBufferApi::class, ExperimentalAtomicApi::class)

package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.NativeMemoryAccess
import com.ditchoom.buffer.OpenedHere
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.PoolReleasable
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.ReleasedWhileInUse
import com.ditchoom.buffer.StrictBorrows
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.rangeFits
import com.ditchoom.buffer.unwrapFully
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicIntArray
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmField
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
 * lent by [forEachRun] is valid only inside its call: after the close it is refused, not read.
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
         * inside its call. Each lend is a small object of its own, so that a view that was kept is refused for good. A run
         * shared with another handle ([share]) is lent as a slice, because the other owner may be reading the same memory.
         */
        inline fun forEachRun(block: (ReadBuffer) -> Unit) {
            // Strict mode (tests): pinned for the whole walk, so a close on another thread meanwhile throws.
            val pinned = StrictBorrows.enabled && segmentsPin(handle)
            try {
                val runs = segmentsRunCount(handle)
                var i = 0
                while (i < runs) {
                    block(segmentsRunView(handle, i))
                    i++
                }
            } finally {
                if (pinned) segmentsUnpin(handle)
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
fun openSegmentCount(): Int = SegmentTable.openCount()

@PublishedApi
internal fun segmentsSize(handle: Long): Int = SegmentTable.sizeOf(handle)

@PublishedApi
internal fun segmentsRunCount(handle: Long): Int = SegmentTable.runCount(handle)

/** Strict mode: one more read under way on [handle]'s slot. Pinned before the generation is checked (see [SegTable.close]). */
@PublishedApi
internal fun segmentsPin(handle: Long): Boolean {
    SegmentTable.pin(handle)
    return true
}

@PublishedApi
internal fun segmentsUnpin(handle: Long) = SegmentTable.unpin(handle)

/**
 * Strict mode: where every value opened in strict run [epoch] and still open was opened, one [OpenedHere] each. Empty when
 * every one was closed. Only meaningful while nothing else opens or closes values.
 */
@InternalBufferApi
fun openSegmentsOf(epoch: Int): List<OpenedHere> = SegmentTable.openedIn(epoch)

/** A value still open in a strict run: where it was opened, what it pins (its runs' capacity split over the handles sharing them), its run count. */
@InternalBufferApi
class OpenSegmentsDetail internal constructor(
    val handle: Long,
    val site: OpenedHere,
    val pinnedBytes: Int,
    val runCount: Int,
)

/** As [openSegmentsOf], with what each open value pins. For the test kit. */
@InternalBufferApi
fun openSegmentsDetailOf(epoch: Int): List<OpenSegmentsDetail> = SegmentTable.openedDetailIn(epoch)

/** Run [run] as lent to a reader outside the library, who may keep it: a view of its own per lend, refused once the run goes back. */
@InternalBufferApi
fun segmentsRunView(
    handle: Long,
    run: Int,
): ReadBuffer = SegmentTable.runView(handle, run)

/**
 * The bytes of memory the handle keeps alive: the capacity of every link it holds, not the bytes it carries. A value
 * in a 64 KiB run costs 64 KiB; a compacted one costs its size. For tests and memory accounting.
 */
@InternalBufferApi
fun ByteSegments.retainedBytesOf(): Long = SegmentTable.retainedBytes(handle)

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

/** The release of a buffer that was taken over: freed as its owner would free it (nothing happens to one that the garbage collector frees). */
internal val DropReference: RunKind = RunKind.Foreign { it.freeIfNeeded() }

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
    // One flat table, replaced (never edited) when it grows: a lookup is one volatile load of the table and one index, where
    // chunks of chunks cost a second dependent load on every handle use.
    private val table = AtomicReference<Array<Any?>>(emptyArray())
    private val head = AtomicLong(pack(0, NIL))

    @Suppress("UNCHECKED_CAST")
    fun get(index: Int): T = table.load()[index] as T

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
        val seen = table.load()
        val size = 1 shl chunkBits
        val base = seen.size
        val grown = arrayOfNulls<Any?>(base + size)
        seen.copyInto(grown)
        for (k in 0 until size) grown[base + k] = make(base + k)
        if (!table.compareAndSet(seen, grown)) return // another thread grew first: take its nodes
        for (k in size - 1 downTo 0) push(grown[base + k] as T)
    }

    fun capacity(): Int = table.load().size

    /** Nodes in the free stack, walked from the head. */
    fun freeCount(): Int {
        var n = 0
        var at = (head.load() and LOW).toInt()
        while (at != NIL) {
            n++
            at = get(at).next
        }
        return n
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
    turn: Int = FIRST_TURN,
) : Lender(turn),
    FreeNode {
    override var next: Int = -1

    // One reference while free or held by one handle: a free link keeps it, so taking one stores nothing.
    val refs = AtomicInt(1)
    var buffer: ReadBuffer = NoBuffer
    var kind: RunKind = DropReference

    /** The link's limit when it was sealed: every run's end is inside it. */
    var cap: Int = 0

    /**
     * A view of [bytes], this link's memory or a slice of it: a new object per lend, 32 B on the JVM.
     *
     * Do not keep it here to lend it again. Across values, a reader who kept it could not tell the two lends apart. Within one value, a close
     * on another thread can land while the view is made: the link is free by then, and the next value would be lent a view of nothing.
     */
    fun viewOf(bytes: ReadBuffer): ReadBuffer =
        if (bytes is PlatformBuffer) RunView(this, if (bytes is IoRun) bytes.live() else bytes, turn) else ReadRunView(this, bytes, turn)

    /** The memory goes back: every view of it is refused from here on. */
    fun goBack() = endTurn()

    /** False once the turns are used up: the next one would be the turn of something lent long ago, so the link is left to the collector. */
    val hasTurns: Boolean get() = turn != Int.MAX_VALUE
}

/**
 * A handle's slot: its state word, and the runs the handle holds.
 *
 * The state word is the generation. A handle of generation g is live while the state is g. A close moves g to g+1 by
 * one compare-and-set; the next owner makes its handle from g+1. A give-away moves g to g+1 and returns that handle. So
 * the number only goes up, a handle names one generation, and a stale handle never matches again.
 */
internal class SegSlot(
    override val index: Int,
    private val table: SegTable,
) : FreeNode {
    override var next: Int = -1
    val state = AtomicLong(1L) // generation 0 is never made: a zero handle is never valid

    /** Strict mode: reads under way ([ByteSegments.forEachRun]); a close that finds one throws [ReleasedWhileInUse]. */
    val pins = AtomicInt(0)

    /** Strict mode: where the value now open was opened, cleared by its close. Never written while strict mode is off. */
    var opened: OpenedHere? = null

    var size = 0
    var linkCount = 0
    var runCount = 0
    var linkIds = IntArray(INITIAL)

    /** The links [linkIds] names, in the same order, so a read or a close reaches a link without a table lookup. */
    var linkObjs = arrayOfNulls<SegLink>(INITIAL)

    /**
     * Links this slot keeps for its next value: a link whose last reference dropped while this slot was closing goes here
     * instead of to the shared free stack, and [link] takes from here first. Touched only by whoever holds the slot (its
     * owner while it is open, the one closer while it is closing, the one opener after), so it needs no atomic: this is
     * what makes a one-run value's open and close two stack operations and a state compare-and-set, not four stack
     * operations more.
     */
    private val spares = arrayOfNulls<SegLink>(MAX_SPARES)
    private var spareCount = 0
    var runLink = IntArray(INITIAL)
    var runLinkObj = arrayOfNulls<SegLink>(INITIAL)
    var runStart = IntArray(INITIAL)
    var runEnd = IntArray(INITIAL)

    /** Adds [buffer] as a link of this handle (one reference), and returns its id. */
    fun link(
        buffer: ReadBuffer,
        kind: RunKind,
    ): Int = addLink(buffer, kind).index

    /** [link], returning the link itself. */
    fun addLink(
        buffer: ReadBuffer,
        kind: RunKind,
    ): SegLink {
        val link = if (spareCount > 0) spares[--spareCount]!! else table.links.pop()
        link.buffer = buffer
        link.kind = kind
        link.cap = buffer.limit()
        appendLink(link)
        return link
    }

    /** Lists [link] as one this handle holds. */
    fun appendLink(link: SegLink) {
        if (linkCount == linkIds.size) {
            linkIds = linkIds.copyOf(linkCount * 2)
            linkObjs = linkObjs.copyOf(linkCount * 2)
        }
        linkIds[linkCount] = link.index
        linkObjs[linkCount] = link
        linkCount++
    }

    /** Adds the bytes `[start, end)` of link [id] as the next run. Empty runs are not kept. */
    fun run(
        id: Int,
        start: Int,
        end: Int,
    ) = run(table.links.get(id), start, end)

    /** [run] by link object, which is what a reader then uses without a lookup. */
    fun run(
        link: SegLink,
        start: Int,
        end: Int,
    ) {
        if (end == start) return
        if (runCount == runLink.size) {
            val grown = runCount * 2
            runLink = runLink.copyOf(grown)
            runLinkObj = runLinkObj.copyOf(grown)
            runStart = runStart.copyOf(grown)
            runEnd = runEnd.copyOf(grown)
        }
        runLink[runCount] = link.index
        runLinkObj[runCount] = link
        runStart[runCount] = start
        runEnd[runCount] = end
        runCount++
        size += end - start
    }

    fun runLength(run: Int): Int = runEnd[run] - runStart[run]

    /** The arrays outlive a value: an index past its runs would name a run of the one before. */
    fun checkRun(run: Int) {
        if (run < 0 || run >= runCount) throw IndexOutOfBoundsException("run $run of $runCount")
    }

    /** Checks that `[from, from + length)` lies inside run [run]: the memory around it is another run's, or nobody's. */
    fun checkInRun(
        run: Int,
        from: Int,
        length: Int,
    ) {
        checkRun(run)
        if (!rangeFits(from, length, runLength(run))) {
            throw IndexOutOfBoundsException("$length byte(s) at $from are outside the run of ${runLength(run)}")
        }
    }

    /** Keeps the free [link] for this slot's next value, or says no (false) when this slot holds its share already. */
    fun park(link: SegLink): Boolean {
        if (spareCount == MAX_SPARES) return false
        spares[spareCount++] = link
        return true
    }

    fun reset() {
        size = 0
        linkCount = 0
        runCount = 0
    }

    private companion object {
        const val INITIAL = 4
        const val MAX_SPARES = 4
    }
}

// A slot's state is its generation alone. A close moves g to g+1, so every handle of generation g is dead at once, and the
// next handle made from the slot is g+1: nobody holds it before [SegmentTable.begin] mints it, so a free slot needs no
// separate state and opening one stores nothing.
private fun openState(generation: Long): Long = generation and GENERATION_MASK

private fun freeState(generation: Long): Long = generation and GENERATION_MASK

/** What a link over a buffer that does not report its capacity is taken to pin: a read buffer's usual size. */
private const val UNREPORTED_CAPACITY = 64 * 1024

private const val GENERATION_BITS = 36
private const val GENERATION_MASK = (1L shl GENERATION_BITS) - 1

/** The empty buffer a link points at while it is free, so a link has a buffer and no null. */
private val NoBuffer: ReadBuffer = BufferFactory.managed().allocate(0.bytes)

/**
 * Every [ByteSegments] handle and every link of one table. A handle is `slot shl 36 or generation`: 27 bits of slot and
 * 36 of generation, so it stays a non-negative Long. A handle is stale when the slot's state is no longer Open of its
 * generation; every use checks that before reading anything the slot holds.
 *
 * The library has one, [SharedSegmentTable]. A test makes its own, so a model checker that rewinds the fields it saw written
 * between runs (but not the atomics) never sees one run's slots and links in the next.
 */
internal open class SegTable(
    /** The turn a new link starts in. */
    private val firstTurn: Int = Lender.FIRST_TURN,
) {
    val slots = FreeList(SLOT_CHUNK_BITS) { SegSlot(it, this) }
    val links = FreeList(LINK_CHUNK_BITS) { SegLink(it, firstTurn) }

    /**
     * One free slot a stripe keeps in a cell (its index plus one; zero is empty), 128 B apart. A thread opens the slot its
     * stripe's last close left: one exchange, where the free stack costs a load and a stamped compare-and-set each way. A
     * cell holds a slot the stack does not, so a slot is in exactly one place.
     */
    private val cells = AtomicIntArray(STRIPES * STRIDE)

    /** Slots out right now: the table size less the free stack and the cells. Only meaningful while nothing else touches it. */
    fun openCount(): Int {
        var cached = 0
        for (i in 0 until STRIPES) if (cells.loadAt(i * STRIDE) != 0) cached++
        return slots.capacity() - slots.freeCount() - cached
    }

    /** The thread's stripe hint; a test fixes it, so a replayed interleaving meets the same cell. */
    internal open fun stripeHint(): Int = currentThreadHint()

    private fun cellOf(): Int = (stripeHint() and (STRIPES - 1)) * STRIDE

    private fun takeSlot(): SegSlot {
        val cell = cellOf()
        if (cells.loadAt(cell) != 0) {
            val held = cells.exchangeAt(cell, 0)
            if (held != 0) return slots.get(held - 1)
        }
        return slots.pop()
    }

    private fun freeSlot(slot: SegSlot) {
        val cell = cellOf()
        if (cells.loadAt(cell) == 0 && cells.compareAndSetAt(cell, 0, slot.index + 1)) return
        slots.push(slot)
    }

    /** Opens an empty handle for a builder to fill: [SegSlot.link] and [SegSlot.run], then it is a [ByteSegments]. */
    fun begin(): Long = handleOf(beginSlot())

    /** [begin], returning the slot (its [handleOf] is the handle), so a builder does not look the slot up again. */
    fun beginSlot(): SegSlot {
        val slot = takeSlot()
        slot.reset()
        if (StrictBorrows.enabled) slot.opened = OpenedHere(StrictBorrows.epoch, "ByteSegments")
        return slot
    }

    fun handleOf(slot: SegSlot): Long = (slot.index.toLong() shl GENERATION_BITS) or slot.state.load()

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

    fun retainedBytes(handle: Long): Long {
        val slot = live(handle)
        var total = 0L
        for (i in 0 until slot.linkCount) total += slot.linkObjs[i]!!.cap
        return total
    }

    /** What the handle pins, each link's capacity shared by the handles holding it; see [segmentsPinnedShare]. */
    fun pinnedShare(handle: Long): Int {
        val slot = live(handle)
        var total = 0L
        for (i in 0 until slot.linkCount) {
            val link = slot.linkObjs[i]!!
            val capacity = (link.buffer as? PlatformBuffer)?.capacity ?: UNREPORTED_CAPACITY
            total += capacity / maxOf(1, link.refs.load())
        }
        return minOf(total, Int.MAX_VALUE.toLong()).toInt()
    }

    fun runStartOf(
        handle: Long,
        run: Int,
    ): Int = live(handle).also { it.checkRun(run) }.runStart[run]

    fun runLengthOf(
        handle: Long,
        run: Int,
    ): Int = live(handle).also { it.checkRun(run) }.runLength(run)

    /** Run [run] for a reader who may keep what it gets: a view, refused once the run went back. */
    fun runView(
        handle: Long,
        run: Int,
    ): ReadBuffer = lend(handle, run) { link, bytes -> link.viewOf(bytes) }

    /** Run [run] for a reader of the library that is done with it before the handle moves on: the memory itself. */
    fun runInPlace(
        handle: Long,
        run: Int,
    ): ReadBuffer = lend(handle, run) { _, bytes -> bytes }

    private inline fun lend(
        handle: Long,
        run: Int,
        view: (SegLink, ReadBuffer) -> ReadBuffer,
    ): ReadBuffer {
        val slot = live(handle)
        slot.checkRun(run)
        val open = openState(handle)
        val link = slot.runLinkObj[run]!!
        val start = slot.runStart[run]
        val end = slot.runEnd[run]
        val buffer = link.buffer
        val refs = link.refs.load()
        // A second look before anything is written: a close from another thread that got in after the first check has
        // already put the link back (its buffer is gone), and the view would be of memory that may be someone else's.
        if (slot.state.load() != open) throw SegmentsGone()
        val lent: ReadBuffer
        if (refs == 1) {
            // Held by this handle alone: re-point the link itself, as the chain's own hand-out did.
            buffer.setLimit(link.cap)
            buffer.position(start)
            buffer.setLimit(end)
            lent = view(link, buffer)
        } else {
            // Another handle holds it, possibly reading it now: leave its cursor alone and lend a slice.
            // Cut from the memory itself: a slice of a pooled handle holds a reference that nobody would give back.
            lent = view(link, reaching(link, buffer, end) { it.unwrapFully().slice(start, end - start, it.byteOrder) })
        }
        // A third, after: a close that raced the write above is refused rather than handed a view of a returned buffer.
        if (slot.state.load() != open) throw SegmentsGone()
        return lent
    }

    /**
     * [cut], which slices [buffer], the memory of [link], up to [end]. A run lent in place left the limit at its own end, which is enough for a
     * slice of that run; for one further on the limit is opened and, while this handle alone holds the link, set back: somebody may still read
     * what was lent, up to its limit. A link with other holders keeps the open limit: they may be slicing now, and each is lent slices.
     */
    private inline fun <R> reaching(
        link: SegLink,
        buffer: ReadBuffer,
        end: Int,
        cut: (ReadBuffer) -> R,
    ): R {
        val limit = buffer.limit()
        if (end <= limit) return cut(buffer)
        buffer.setLimit(link.cap)
        try {
            return cut(buffer)
        } finally {
            if (link.refs.load() == 1) buffer.setLimit(limit)
        }
    }

    /** Whether run [run] of [handle] is a pooled run of the io pool. */
    fun ioRun(
        handle: Long,
        run: Int,
    ): IoRun? {
        val slot = live(handle)
        slot.checkRun(run)
        val link = slot.runLinkObj[run]!!
        return if (link.kind is RunKind.Pooled) (link.buffer as? IoRun)?.takeIf { it.pool.hooked } else null
    }

    fun share(handle: Long): Long {
        val source = live(handle)
        val copy = begin()
        val target = slotOf(copy)
        for (i in 0 until source.linkCount) {
            val link = source.linkObjs[i]!!
            val _ = link.refs.fetchAndAdd(1)
            target.appendLink(link)
        }
        for (i in 0 until source.runCount) target.run(source.runLinkObj[i]!!, source.runStart[i], source.runEnd[i])
        if (slotState(source) != openState(handle)) {
            // Closed under us (a misuse: two threads on one handle). Undo and refuse.
            close(copy)
            throw SegmentsGone()
        }
        return copy
    }

    /**
     * Adds bytes `[from, from + length)` of run [run] of [source] to [target] as its next run, sharing the run's memory:
     * one more reference on its link, which [target]'s close drops. [source] is unchanged.
     */
    fun appendShared(
        target: Long,
        source: Long,
        run: Int,
        from: Int,
        length: Int,
    ) {
        val s = live(source)
        val t = live(target)
        s.checkInRun(run, from, length)
        val link = s.runLinkObj[run]!!
        val _ = link.refs.fetchAndAdd(1)
        t.appendLink(link)
        val start = s.runStart[run] + from
        t.run(link, start, start + length)
    }

    private fun slotState(slot: SegSlot): Long = slot.state.load()

    fun giveAway(handle: Long): Long {
        val slot = slotOf(handle)
        val generation = handle and GENERATION_MASK
        if (!slot.state.compareAndSet(openState(generation), openState(generation + 1))) throw SegmentsGone()
        if (StrictBorrows.enabled) refuseIfPinned(slot, "ByteSegments given away")
        return (slot.index.toLong() shl GENERATION_BITS) or ((generation + 1) and GENERATION_MASK)
    }

    fun close(handle: Long) {
        val slot = slotOf(handle)
        val generation = handle and GENERATION_MASK
        if (!slot.state.compareAndSet(openState(generation), freeState(generation + 1))) return
        if (StrictBorrows.enabled) {
            // Moved first, then looked: a read that pins after the move sees it gone, one that pinned before is seen here.
            refuseIfPinned(slot, "ByteSegments")
            slot.opened = null
        }
        giveBack(slot)
    }

    /**
     * Finishes a close that strict mode refused (the slot and its runs were kept out, and stay out until now): for a test
     * that must leave the table as it found it. Only once no read is in flight.
     */
    internal fun reclaimRefused(handle: Long) {
        val slot = slotOf(handle)
        check(slot.state.load() == freeState((handle and GENERATION_MASK) + 1) && slot.pins.load() == 0)
        giveBack(slot)
    }

    /** Gives back every link [slot] still holds, and the slot. A release that throws keeps none of the others: the first throwable comes out at the end. */
    private fun giveBack(slot: SegSlot) {
        // Ours alone from here: nobody else can reach the slot's fields until it is pushed back.
        val count = slot.linkCount
        val ids = slot.linkIds
        val objs = slot.linkObjs
        var thrown: Throwable? = null
        for (i in 0 until count) {
            if (ids[i] == RELEASED) continue
            try {
                releaseLink(slot, objs[i]!!)
            } catch (e: Throwable) {
                if (thrown == null) thrown = e else thrown.addSuppressed(e)
            }
        }
        freeSlot(slot)
        if (thrown != null) throw thrown
    }

    /**
     * Strict mode: a read of [slot] is under way, so the close or give-away that just moved its generation gives nothing back
     * (the slot and its runs stay out, so the read never meets reused memory) and throws [ReleasedWhileInUse].
     */
    private fun refuseIfPinned(
        slot: SegSlot,
        what: String,
    ) {
        if (slot.pins.load() == 0) return
        val failure = ReleasedWhileInUse(what)
        StrictBorrows.failed(failure)
        throw failure
    }

    /** Strict mode: one more read of [handle] under way; before its generation is checked, so a close in between sees it. */
    fun pin(handle: Long) {
        val _ = slotOf(handle).pins.fetchAndAdd(1)
    }

    fun unpin(handle: Long) {
        val _ = slotOf(handle).pins.fetchAndAdd(-1)
    }

    /** Strict mode: the sites of values opened in [epoch] and still open. */
    fun openedIn(epoch: Int): List<OpenedHere> {
        val found = ArrayList<OpenedHere>()
        for (i in 0 until slots.capacity()) {
            val site = slots.get(i).opened ?: continue
            if (site.epoch == epoch) found += site
        }
        return found
    }

    /** Strict mode: as [openedIn], each with what its value pins and how many runs it holds. */
    fun openedDetailIn(epoch: Int): List<OpenSegmentsDetail> {
        val found = ArrayList<OpenSegmentsDetail>()
        for (i in 0 until slots.capacity()) {
            val slot = slots.get(i)
            val site = slot.opened ?: continue
            if (site.epoch != epoch) continue
            val handle = handleOf(slot)
            // A value closed while this walks no longer has a live handle: it is not open any more.
            val pinned =
                try {
                    pinnedShare(handle)
                } catch (_: SegmentsGone) {
                    continue
                }
            found += OpenSegmentsDetail(handle, site, pinned, runCount(handle))
        }
        return found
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
                releaseLink(slot, slot.linkObjs[i]!!)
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
    ): ReadBuffer {
        val slot = live(handle)
        slot.checkInRun(run, from, length)
        val id = slot.runLink[run]
        val link = slot.runLinkObj[run]!!
        val start = slot.runStart[run] + from
        val inner = reaching(link, link.buffer, start + length) { it.slice(start, length) }
        val _ = link.refs.fetchAndAdd(1)
        // The slice keeps what the run is: a writable platform buffer, or a read-only one (an Apple NW chunk), and native memory
        // access when the run has it. Chosen once per slice, not per read.
        val native = inner as? NativeMemoryAccess
        return when {
            inner !is PlatformBuffer ->
                if (native != null) NativeReadRunSlice(inner, id, this, native) else ReadRunSlice(inner, id, this)
            inner is PoolReleasable ->
                if (native != null) NativePooledRunSlice(inner, id, this) else PooledRunSlice(inner, id, this)
            else -> if (native != null) NativeRunSlice(inner, id, this) else RunSlice(inner, id, this)
        }
    }

    /** Drops one reference of link [id], which a [RunSlice] held. */
    fun dropRetained(id: Int) = releaseLink(null, links.get(id))

    /**
     * Drops one reference of link [id]; the last one frees it: kept by [closing] (a slot the caller holds, so a plain
     * store) for its next value, or pushed to the free stack when there is no such slot or it holds its share.
     */
    private fun releaseLink(
        closing: SegSlot?,
        link: SegLink,
    ) {
        // A link this handle alone holds (the usual one) has no other holder to race: no write, and it stays at one.
        if (link.refs.load() != 1) {
            if (link.refs.fetchAndAdd(-1) != 1) return // another handle still holds it
            link.refs.store(1) // the others dropped first: this is the last, and a free link is at one
        }
        val buffer = link.buffer
        val kind = link.kind
        link.buffer = NoBuffer
        link.goBack()
        if (link.hasTurns && (closing == null || !closing.park(link))) links.push(link)
        when (kind) {
            is RunKind.Pooled -> kind.pool.release(buffer as PlatformBuffer)
            is RunKind.Foreign -> kind.release.release(buffer)
            is RunKind.Kept -> {
                try {
                    buffer.freeIfNeeded()
                } finally {
                    kind.credit.paid()
                }
            }
        }
    }
}

/** A link id in a slot's list that [SegTable.releasePassed] already gave back. */
private const val RELEASED = -1

private const val STRIPES = 4
private const val STRIDE = 32 // Ints: 128 B between cells
private const val SLOT_CHUNK_BITS = 6
private const val LINK_CHUNK_BITS = 7

/** The process-wide table every [ByteSegments] handle lives in. */
internal object SharedSegmentTable : SegTable()

/**
 * The table [ByteSegments] handles are made in and read from: [SharedSegmentTable], except while a model-checked test has
 * swapped in a table of its own ([isolateSegmentTable]). A model checker rewinds the plain fields a run wrote (a slot's
 * spare links, a link's buffer) but not the atomics (the free stacks' heads), so a table that outlives a run is handed to
 * the next one half rewound. A test that makes a table per run never meets that; the field is a plain static, which the
 * checker rewinds to the shared table at the end of each run.
 */
@Suppress("ktlint:standard:property-naming")
@JvmField
internal var SegmentTable: SegTable = SharedSegmentTable

/** For a model-checked test: handles made from here on live in a table of their own, with every thread on one stripe. */
@InternalBufferApi
fun isolateSegmentTable() {
    SegmentTable =
        object : SegTable() {
            override fun stripeHint(): Int = 0
        }
}

/** Puts the shared table back after [isolateSegmentTable]. */
@InternalBufferApi
fun restoreSharedSegmentTable() {
    SegmentTable = SharedSegmentTable
}
