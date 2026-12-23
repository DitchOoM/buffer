package com.ditchoom.buffer.pool

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.PoolReleasable

/**
 * Slice of a pooled buffer that tracks parent lifetime via reference counting.
 * When released, decrements the parent's refCount. The parent buffer is returned
 * to the pool only when all slices and the original chunk reference are released.
 *
 * Implements [PlatformBuffer] (writable) by delegating to [inner], which is the
 * concrete slice produced by the underlying buffer's `slice(byteOrder)`. Because
 * `PlatformBuffer.slice()` is contractually a `PlatformBuffer`, every slice
 * returned through a PooledBuffer is writable; writes propagate to the parent
 * buffer's underlying memory.
 *
 * ## Use-after-release safety
 *
 * A [TrackedSlice] aliases the pooled chunk's backing storage. Once the slice is
 * released **and** the parent's refcount reaches zero, that storage returns to the
 * pool's freelist and may be handed to the next acquirer. A retained reference to
 * a released slice would then silently read/write memory it no longer owns.
 *
 * To make that hazard fail fast instead of corrupting silently, every operation goes through [live]
 * ([com.ditchoom.buffer.CheckedBuffer]: no member is forwarded unchecked). The check is two plain field reads (no locking, not
 * volatile: a use on another thread that races the release is a bug in the caller, see [PooledBuffer]);
 * [com.ditchoom.buffer.unwrapFully] and the `nativeMemoryAccess` / `managedMemoryAccess` extensions resolve through the same
 * guard, so interop bridges (`toNativeData`, `toByteArray`, ...) fail fast too.
 *
 * Position, limit, byte order and capacity are answered on a released slice as well: they are numbers of its own, not bytes.
 */
@OptIn(InternalBufferApi::class)
internal class TrackedSlice(
    view: PlatformBuffer,
    parent: PooledBuffer,
) : PooledState(0, view, parent, parent.turnOfSlices, FIRST_TURN),
    PoolReleasable {
    private val parent: PooledBuffer get() = lender as PooledBuffer

    // Mirrors [PooledBuffer]'s atomic-exactly-when-needed choice, and for the same reason: a
    // plain flag here is a lost update. Two threads releasing the SAME slice could both read
    // `released == false` before either wrote it, and each then call `parent.releaseRef()` — two
    // decrements for one slice, so the chunk returns to the pool while the acquirer still holds
    // its own reference. That is a use-after-free, and it is not hypothetical: it is what
    // `TrackedSliceDoubleReleaseLincheckTest` reproduces.
    //
    // The flag is the slice's own [PooledState] word (0 live, 1 released), so no `AtomicInt` object is made beside the slice.
    private val shared: Boolean get() = parent.shared

    /** The chunk's handout: a slice is stale exactly when its chunk is. */
    override val generation: Int get() = parent.generation

    override fun refuse(): Nothing = throw IllegalStateException("Buffer slice has been released back to the pool")

    override fun releaseToPool() {
        end() // also for a caller that loses the claim below: its own later use has to be refused
        // Claim the release before acting on it, so exactly one caller ever reaches releaseRef().
        val claimed =
            if (shared) {
                casState(0, 1)
            } else {
                (loadState() == 0).also { if (it) storeState(1) }
            }
        if (claimed) {
            parent.releaseRef()
            retireState() // a late use of this slice is refused
        }
    }

    // PlatformBuffer-by-delegation would resolve freeNativeMemory() to inner.slice()'s
    // freeNativeMemory, which is detached from the parent's refcount and would never
    // return the underlying pooled buffer to the pool. Route through releaseToPool()
    // instead so consumer-facing `freeNativeMemory()` decrements the parent refcount.
    override fun freeNativeMemory() {
        releaseToPool()
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        live()
        parent.addRef()
        return TrackedSlice(memory.slice(byteOrder), parent)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        live()
        parent.addRef()
        // The range is checked by the inner slice: a bad one must leave the reference count where it was.
        val view =
            try {
                memory.slice(offset, length, byteOrder)
            } catch (e: Throwable) {
                parent.releaseRef()
                throw e
            }
        return TrackedSlice(view, parent)
    }
}
