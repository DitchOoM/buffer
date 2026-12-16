@file:OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)

package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferWrapper
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.CloseableBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.PoolReleasable
import com.ditchoom.buffer.pool.holdsPoolReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration

/** The same factory, tracked: see [TrackingBufferFactory]. */
public fun BufferFactory.tracked(capture: Capture = Capture.Site): TrackingBufferFactory = TrackingBufferFactory(this, capture)

/**
 * A [BufferFactory] that knows, at any moment, which buffers it made are still out, how many bytes they pin, and which code
 * took each one. Give it to the code under test in place of the factory (or pool) it would use.
 *
 * Every buffer is the delegate's own buffer in a thin wrapper that forwards everything: the same capacity, byte order and
 * contents, `allocatesNativeMemory` as the delegate says, and `CloseableBuffer` exactly when the delegate's buffer is one.
 * [BufferWrapper] is implemented, so `nativeMemoryAccess`, `unwrapFully` and the copy-free paths that go through them reach
 * the real buffer.
 *
 * A buffer is out until its owner frees it ([PlatformBuffer.freeNativeMemory]). A slice of a pooled buffer holds a pool
 * reference of its own and is a handle of its own: the run stays out while the owner or any slice is open, and
 * [outstanding] names the handles. A slice of an ordinary buffer holds nothing, so it is never reported.
 *
 * What differs from an untracked buffer:
 * - the object is the wrapper, not the delegate's class: `buffer is DirectJvmBuffer`, `is PooledBuffer` and the pool's
 *   `isPooledChunk()` answer false; `nativeMemoryAccess`, `unwrapFully`, `CloseableBuffer` and `PoolReleasable` answer as the
 *   delegate's buffer does;
 * - a second free is recorded and not forwarded, and `wrapped()` of a freed buffer throws, as a pooled buffer's does;
 * - reads and writes of a freed buffer are not intercepted: the platform catches them (pooled, deterministic native and
 *   wasm buffers throw), and a GC-managed buffer stays readable, as untracked;
 * - `BufferPool.release(buffer)` with a tracked buffer is not the pool's own release: give tracked buffers back with
 *   [PlatformBuffer.freeNativeMemory] (or `use`), which is what a factory's buffers are for. A `BufferPool` itself cannot be
 *   wrapped (it is sealed), so code that takes a `BufferPool` is checked with [sharedPoolChecked] or a tracked pool-backed
 *   factory.
 *
 * Safe to use from any thread; nothing locks. The factory remembers every buffer it made for as long as it lives, so make
 * one per test.
 */
public class TrackingBufferFactory(
    private val delegate: BufferFactory,
    private val capture: Capture = Capture.Site,
) : BufferFactory {
    private val runs = AtomicReference<Runs>(Runs.End)
    private val misuses = AtomicReference<MisuseList>(MisuseList.End)
    private val open = MutableStateFlow(0)
    private val appended = AtomicInt(0)
    private val compactAt = AtomicInt(COMPACT_FLOOR)

    override val allocatesNativeMemory: Boolean get() = delegate.allocatesNativeMemory

    override fun allocate(
        size: ByteCount,
        byteOrder: ByteOrder,
    ): PlatformBuffer = track(delegate.allocate(size, byteOrder))

    @Suppress("NoByteArrayInProd") // BufferFactory.wrap's own signature
    override fun wrap(
        array: ByteArray,
        byteOrder: ByteOrder,
    ): PlatformBuffer = delegate.wrap(array, byteOrder)

    override fun decorate(buffer: PlatformBuffer): PlatformBuffer = delegate.decorate(buffer)

    private fun track(made: PlatformBuffer): PlatformBuffer {
        val run = RunEntry(made.capacity.bytes, Site.here(capture), this)
        while (true) {
            val seen = runs.load()
            if (runs.compareAndSet(seen, Runs.Cons(run, seen))) break
        }
        open.update { it + 1 }
        if ((appended.fetchAndAdd(1) + 1) >= compactAt.load()) compact()
        return wrapperFor(made, run, run.owner)
    }

    /**
     * Forgets the runs that are fully given back, so a test that allocates and frees in a loop does not keep every buffer
     * it ever made. A race with another allocation just skips this round; the next one tries again.
     */
    private fun compact() {
        appended.store(0)
        val seen = runs.load()
        val stillOut = ArrayList<RunEntry>()
        var node = seen
        while (node is Runs.Cons) {
            if (node.run.isOpen()) stillOut += node.run
            node = node.next
        }
        var kept: Runs = Runs.End
        for (i in stillOut.indices.reversed()) kept = Runs.Cons(stillOut[i], kept)
        if (runs.compareAndSet(seen, kept)) compactAt.store(maxOf(COMPACT_FLOOR, stillOut.size * 2))
    }

    internal fun slicedOf(
        view: PlatformBuffer,
        run: RunEntry,
    ): PlatformBuffer {
        val handle = Handle(HandleKind.Slice, Site.here(capture))
        run.addSlice(handle)
        open.update { it + 1 }
        return wrapperFor(view, run, handle)
    }

    internal fun released() {
        open.update { it - 1 }
    }

    internal fun record(misuse: Misuse) {
        while (true) {
            val seen = misuses.load()
            if (misuses.compareAndSet(seen, MisuseList.Cons(misuse, seen))) return
        }
    }

    internal fun siteNow(): Site = Site.here(capture)

    /** Where a free that counts happened: kept only in [Capture.Full], so a clean free costs no stack. */
    internal fun siteOfFirstFree(): Site = if (capture is Capture.Full) Site.here(capture) else Site.Nowhere

    /** What is out right now: runs with at least one open handle, oldest first. */
    public fun outstanding(): Outstanding {
        val out = ArrayList<OutRun>()
        var node = runs.load()
        while (node is Runs.Cons) {
            node.run.outRun()?.let { out += it }
            node = node.next
        }
        out.reverse()
        return Outstanding(out)
    }

    /** Every misuse recorded so far, in the order it happened. */
    public fun misuse(): List<Misuse> {
        val found = ArrayList<Misuse>()
        var node = misuses.load()
        while (node is MisuseList.Cons) {
            found += node.misuse
            node = node.next
        }
        found.reverse()
        return found
    }

    /**
     * Frees [buffer] if this factory made it. A buffer from anywhere else is left alone and a [Misuse.ForeignFree] is
     * recorded, for code that gives buffers back through a helper that could be handed the wrong one.
     */
    public fun free(buffer: PlatformBuffer): FreeResult {
        if (buffer is TrackedBuffer && buffer.run.tracker === this) {
            buffer.freeNativeMemory()
            return FreeResult.Freed
        }
        record(Misuse.ForeignFree(buffer.capacity.bytes, siteNow().origin()))
        return FreeResult.NotMine
    }

    /**
     * Waits, in real time and up to [within], until every handle is closed, for owners that give buffers back from another
     * thread. It wakes when one is closed; it never sleeps and polls nothing. Returns what is still out: empty when
     * everything came back.
     */
    public suspend fun awaitReturned(within: Duration): Outstanding {
        // The real-time dispatcher, so a test's virtual clock cannot run the bound out before another thread has had its turn.
        withContext(Dispatchers.Default) { withTimeoutOrNull(within) { open.first { it == 0 } } }
        return outstanding()
    }
}

private const val COMPACT_FLOOR = 1024

private sealed interface Runs {
    data object End : Runs

    class Cons(
        val run: RunEntry,
        val next: Runs,
    ) : Runs
}

private sealed interface MisuseList {
    data object End : MisuseList

    class Cons(
        val misuse: Misuse,
        val next: MisuseList,
    ) : MisuseList
}

private sealed interface Slices {
    data object End : Slices

    class Cons(
        val handle: Handle,
        val next: Slices,
    ) : Slices
}

/** One handle on a run: open until its first free. */
internal class Handle(
    val kind: HandleKind,
    val site: Site,
) {
    private val state = AtomicInt(OPEN)
    private val freedAt = AtomicReference<Site>(Site.Nowhere)
    val stance = AtomicReference<Stance>(Stance.Leaked)

    val isOpen: Boolean get() = state.load() == OPEN

    /** True for the one caller that closes it. */
    fun close(at: Site): Boolean {
        if (!state.compareAndSet(OPEN, CLOSED)) return false
        freedAt.store(at)
        return true
    }

    fun closedAt(): Site = freedAt.load()

    fun describe(): OpenHandle = OpenHandle(kind, site.origin(), stance.load())

    private companion object {
        const val OPEN = 0
        const val CLOSED = 1
    }
}

/** A run of memory a factory handed out: its owner handle and the slices taken from it. */
internal class RunEntry(
    val capacity: ByteCount,
    val site: Site,
    val tracker: TrackingBufferFactory,
) {
    val owner = Handle(HandleKind.Owner, site)
    private val slices = AtomicReference<Slices>(Slices.End)

    fun addSlice(handle: Handle) {
        while (true) {
            val seen = slices.load()
            if (slices.compareAndSet(seen, Slices.Cons(handle, seen))) return
        }
    }

    fun isOpen(): Boolean = outRun() != null

    /** The run as [OutRun] while any handle is open; a closed run is not out, so there is nothing to describe. */
    fun outRun(): OutRun? {
        val open = ArrayList<OpenHandle>()
        if (owner.isOpen) open += owner.describe()
        var node = slices.load()
        while (node is Slices.Cons) {
            if (node.handle.isOpen) open += node.handle.describe()
            node = node.next
        }
        return if (open.isEmpty()) null else OutRun(capacity, open)
    }

    fun handles(): List<Handle> {
        val all = arrayListOf(owner)
        var node = slices.load()
        while (node is Slices.Cons) {
            all += node.handle
            node = node.next
        }
        return all
    }
}

private fun wrapperFor(
    inner: PlatformBuffer,
    run: RunEntry,
    handle: Handle,
): PlatformBuffer =
    when {
        inner is CloseableBuffer && inner is PoolReleasable -> TrackedCloseableReleasable(inner, run, handle)
        inner is CloseableBuffer -> TrackedCloseable(inner, run, handle)
        inner is PoolReleasable -> TrackedReleasable(inner, run, handle)
        else -> TrackedPlain(inner, run, handle)
    }

/** The wrapper every tracked buffer is. [handle] is what freeing it closes. */
internal abstract class TrackedBuffer(
    protected val inner: PlatformBuffer,
    val run: RunEntry,
    val handle: Handle,
) : PlatformBuffer by inner,
    BufferWrapper {
    override fun wrapped(): PlatformBuffer {
        if (!handle.isOpen) {
            run.tracker.record(Misuse.UseAfterFree(Use.Unwrap, run.capacity, run.site.origin(), run.tracker.siteNow().origin()))
            throw ReleasedBuffer()
        }
        return inner
    }

    override fun freeNativeMemory() {
        if (closeOnce()) inner.freeNativeMemory()
    }

    /** True for the first free of this handle; a later one is recorded as a [Misuse.DoubleFree] and must not reach the buffer. */
    protected fun closeOnce(): Boolean {
        val tracker = run.tracker
        if (handle.close(tracker.siteOfFirstFree())) {
            tracker.released()
            return true
        }
        tracker.record(Misuse.DoubleFree(run.capacity, run.site.origin(), handle.closedAt().origin(), tracker.siteNow().origin()))
        return false
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        noteSlice()
        return viewOf(inner.slice(byteOrder))
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        noteSlice()
        return viewOf(inner.slice(offset, length, byteOrder))
    }

    private fun noteSlice() {
        if (!handle.isOpen) {
            run.tracker.record(Misuse.UseAfterFree(Use.Slice, run.capacity, run.site.origin(), run.tracker.siteNow().origin()))
        }
    }

    private fun viewOf(view: PlatformBuffer): PlatformBuffer = if (view.holdsPoolReference()) run.tracker.slicedOf(view, run) else view

    override fun equals(other: Any?): Boolean = inner == if (other is TrackedBuffer) other.inner else other

    override fun hashCode(): Int = inner.hashCode()

    override fun toString(): String = inner.toString()
}

private class TrackedPlain(
    inner: PlatformBuffer,
    run: RunEntry,
    handle: Handle,
) : TrackedBuffer(inner, run, handle)

private class TrackedCloseable(
    inner: PlatformBuffer,
    run: RunEntry,
    handle: Handle,
) : TrackedBuffer(inner, run, handle),
    CloseableBuffer {
    override val isFreed: Boolean get() = !handle.isOpen || (inner as CloseableBuffer).isFreed
}

/** A pooled slice: code that frees it by [PoolReleasable.releaseToPool] (the framed encoder does) reaches the real slice. */
private class TrackedReleasable(
    inner: PlatformBuffer,
    run: RunEntry,
    handle: Handle,
) : TrackedBuffer(inner, run, handle),
    PoolReleasable {
    override fun releaseToPool() {
        if (closeOnce()) (inner as PoolReleasable).releaseToPool()
    }
}

private class TrackedCloseableReleasable(
    inner: PlatformBuffer,
    run: RunEntry,
    handle: Handle,
) : TrackedBuffer(inner, run, handle),
    CloseableBuffer,
    PoolReleasable {
    override val isFreed: Boolean get() = !handle.isOpen || (inner as CloseableBuffer).isFreed

    override fun releaseToPool() {
        if (closeOnce()) (inner as PoolReleasable).releaseToPool()
    }
}

/** A buffer was asked for its memory after it was freed. */
internal class ReleasedBuffer : IllegalStateException()
