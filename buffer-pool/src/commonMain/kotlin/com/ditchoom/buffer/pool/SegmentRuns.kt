@file:OptIn(InternalBufferApi::class, ExperimentalAtomicApi::class)

package com.ditchoom.buffer.pool

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.NativeMemoryAccess
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.PoolReleasable
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.bytes
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

// Run-by-run reading of a ByteSegments that a stream processor owns. For the library's own modules (a stream
// processor, a transform); not for apps. A reader walks the runs in order: it reads a run through a window, and
// gives the run back once it has read past it, so the memory returns as the stream advances, not when it ends.

/** How many runs the handle holds. */
@InternalBufferApi
fun segmentsRunTotal(handle: Long): Int = SegmentTable.runCount(handle)

/** The length of run [run] in bytes. */
@InternalBufferApi
fun segmentsRunBytes(
    handle: Long,
    run: Int,
): Int = SegmentTable.runLengthOf(handle, run)

/**
 * Run [run] with its first [consumed] bytes read past: position at the first unread byte, limit at the run's end.
 * The view is re-pointed by every call that names the same memory, so it is valid only until the next call on this
 * handle. Allocates nothing when this handle alone holds the run; a run shared with another handle comes as a slice.
 */
@InternalBufferApi
fun segmentsRunWindow(
    handle: Long,
    run: Int,
    consumed: Int,
): ReadBuffer {
    val view = SegmentTable.runView(handle, run)
    if (consumed > 0) view.position(view.position() + consumed)
    return view
}

/**
 * Gives back run [run], which the reader has read past, and every run before it that is still held. A link a later
 * run still reads stays. Past the last run the handle is closed. Runs are given back in order, once each.
 */
@InternalBufferApi
fun releaseSegmentsRun(
    handle: Long,
    run: Int,
) = SegmentTable.releasePassed(handle, run)

/**
 * Bytes `[from, from + length)` of run [run] as a buffer of its own: it keeps the run's memory out of the pool until
 * it is freed (`freeIfNeeded()`: [PlatformBuffer.freeNativeMemory] for a platform run, [PoolReleasable.releaseToPool] for a read-only one such as an
 * Apple NW chunk), whatever the handle does meanwhile. It exposes [NativeMemoryAccess] when the run does.
 */
@InternalBufferApi
fun segmentsRunSlice(
    handle: Long,
    run: Int,
    from: Int,
    length: Int,
): ReadBuffer = SegmentTable.retainedSlice(handle, run, from, length)

/**
 * Segments whose runs are the unread bytes `[position, limit)` of each of [runs], for memory somebody else owns (a
 * transport's region, a test's buffer): [release] is called once per buffer, when the last reader gives its memory back.
 * A buffer with nothing to read holds no run but is released all the same.
 */
@InternalBufferApi
fun foreignByteSegments(
    runs: List<ReadBuffer>,
    release: (ReadBuffer) -> Unit,
): ByteSegments {
    val handle = SegmentTable.begin()
    val slot = SegmentTable.slotOf(handle)
    val kind = RunKind.Foreign(ForeignRelease(release))
    for (buffer in runs) slot.run(slot.addLink(buffer, kind), buffer.position(), buffer.limit())
    return byteSegmentsOf(handle)
}

/**
 * How runs over memory somebody else owns go back, made once per owner and reused for every run it lends: a lend through
 * [byteSegmentsOfRun] then allocates nothing. [release] is called once per run, with the buffer that was lent, when the
 * last reader gives it back. The lent buffer stays a plain buffer (no wrapper), so readers keep its fast copy paths.
 */
@InternalBufferApi
class RunRelease(
    release: (ReadBuffer) -> Unit,
) {
    internal val kind: RunKind = RunKind.Foreign(ForeignRelease(release))
}

/**
 * One run over [run]'s unread bytes `[position, limit)`, for memory somebody else owns (a transport's kept slice of its
 * receive chunk): closing the segments calls [release] once, with [run]. Allocates nothing once warm.
 */
@InternalBufferApi
fun byteSegmentsOfRun(
    run: ReadBuffer,
    release: RunRelease,
): ByteSegments {
    val handle = SegmentTable.begin()
    val slot = SegmentTable.slotOf(handle)
    slot.run(slot.link(run, release.kind), run.position(), run.limit())
    return byteSegmentsOf(handle)
}

/**
 * One run over [chunk]'s unread bytes `[position, limit)`, for a receiver that takes a plain buffer over: freeing the
 * stream's hold calls [PlatformBuffer.freeNativeMemory] on [chunk] (a no-op unless it is pooled), once. A chunk with
 * nothing to read holds no run but is freed with the handle all the same. Allocates nothing once warm: the handle's
 * slot and link are reused.
 */
@InternalBufferApi
fun byteSegmentsOfChunk(chunk: ReadBuffer): ByteSegments {
    val handle = SegmentTable.begin()
    val slot = SegmentTable.slotOf(handle)
    slot.run(slot.addLink(chunk, DropReference), chunk.position(), chunk.limit())
    return byteSegmentsOf(handle)
}

/** A slice that holds its run's link until freed, once. */
internal open class RunSlice(
    protected val inner: PlatformBuffer,
    private val linkId: Int,
    private val table: SegTable,
) : PlatformBuffer by inner {
    private val freed = AtomicInt(0)

    override fun freeNativeMemory() {
        if (freed.compareAndSet(0, 1)) {
            dropInner()
            table.dropRetained(linkId)
        }
    }

    /** What the slice holds besides the link: nothing, for memory the link's own release gives back. */
    protected open fun dropInner() {}
}

/**
 * A slice of a pooled chunk ([PooledBuffer]): the slice itself holds a count on the chunk, which it drops when freed, so
 * the chunk goes back to its pool once the link and every slice are gone.
 */
internal open class PooledRunSlice(
    inner: PlatformBuffer,
    linkId: Int,
    table: SegTable,
) : RunSlice(inner, linkId, table) {
    override fun dropInner() = inner.freeNativeMemory()
}

/** [RunSlice] over native memory: the address and size of the run's slice are the slice's own. */
internal class NativeRunSlice(
    inner: PlatformBuffer,
    linkId: Int,
    table: SegTable,
    native: NativeMemoryAccess,
) : RunSlice(inner, linkId, table),
    NativeMemoryAccess by native

/** [PooledRunSlice] over native memory. */
internal class NativePooledRunSlice(
    inner: PlatformBuffer,
    linkId: Int,
    table: SegTable,
    native: NativeMemoryAccess,
) : PooledRunSlice(inner, linkId, table),
    NativeMemoryAccess by native

/**
 * A slice of a run that is not a [PlatformBuffer] (an Apple NW chunk is read-only): a [ReadBuffer] that holds its run's link until
 * released ([PoolReleasable.releaseToPool], which `freeIfNeeded()` calls), once.
 */
internal open class ReadRunSlice(
    protected val inner: ReadBuffer,
    private val linkId: Int,
    private val table: SegTable,
) : ReadBuffer by inner,
    PoolReleasable {
    private val freed = AtomicInt(0)

    override fun releaseToPool() {
        if (freed.compareAndSet(0, 1)) table.dropRetained(linkId)
    }
}

/** [ReadRunSlice] over native memory. */
internal class NativeReadRunSlice(
    inner: ReadBuffer,
    linkId: Int,
    table: SegTable,
    native: NativeMemoryAccess,
) : ReadRunSlice(inner, linkId, table),
    NativeMemoryAccess by native

/**
 * The memory the handle keeps from being reused: each link's capacity (a buffer that does not report one counts as
 * 64 KiB) divided by the handles holding the link, so slices of one run that are all held share what the run pins.
 * Allocates nothing.
 */
@InternalBufferApi
fun segmentsPinnedShare(handle: Long): Int = SegmentTable.pinnedShare(handle)

/**
 * A buffer for bytes a holder keeps for a while, of capacity at most four times [size] (and at least [size]): from the
 * io pool, the smallest of its classes (256 B up); from any other pool, what [BufferPool.acquire] gives when that is not
 * larger, else the same from the io pool. Always pooled, so a slice of it outlives the holder's release. Freed like any
 * acquired buffer.
 */
@InternalBufferApi
fun acquireKept(
    pool: BufferPool,
    size: Int,
): ReadWriteBuffer {
    if (pool is IoBufferPool) return pool.acquireSmall(size)
    val pooled = pool.acquire(size.bytes)
    if (pooled.capacity <= size.toLong() * KEPT_MAX_RATIO) return pooled
    pool.release(pooled)
    return IoBufferPool.shared.acquireSmall(size)
}

private const val KEPT_MAX_RATIO = 4

/** A new, empty handle to build segments run by run with [segmentsAppendShared] and [segmentsAppendChunk]. */
@InternalBufferApi
fun segmentsBegin(): Long = SegmentTable.begin()

/** Bytes `[from, from + length)` of run [run] of [source], shared (no copy) as the next run of [target]. */
@InternalBufferApi
fun segmentsAppendShared(
    target: Long,
    source: Long,
    run: Int,
    from: Int,
    length: Int,
) = SegmentTable.appendShared(target, source, run, from, length)

/** [chunk]'s unread bytes as the next run of [target], taken over: [target]'s close frees [chunk] once. */
@InternalBufferApi
fun segmentsAppendChunk(
    target: Long,
    chunk: ReadBuffer,
) {
    val slot = SegmentTable.slotOf(target)
    slot.run(slot.link(chunk, DropReference), chunk.position(), chunk.limit())
}
