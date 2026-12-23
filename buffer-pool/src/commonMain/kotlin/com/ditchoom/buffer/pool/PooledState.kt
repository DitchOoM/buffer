package com.ditchoom.buffer.pool

import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.CheckedReadBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer

/**
 * One machine word of state that a pooled handle keeps in itself: the handle IS the counter, so no `AtomicInt` object is
 * allocated beside it. On Kotlin/Native an `AtomicInt` is a heap object, so the two counters this replaced were two
 * objects per acquire on top of the handle (3.03 objects an operation, against 1.03 for `deterministic()`).
 *
 * [loadState] is a volatile read. [storeState] is for a handle that one thread owns (a `SingleThreaded` pool's): it
 * needs no barrier that costs a full fence, because nothing races it. [casState] is the atomic compare-and-set a
 * `MultiThreaded` pool's handle uses ([shared]). The word lives in a field of this class and is reached through the
 * platform's field-level atomic: `AtomicIntegerFieldUpdater` on JVM and Android (no object beside the handle), a plain
 * field where there is one thread (JS, wasmJs). Kotlin/Native has no public field-level atomic (`compareAndSetField` is
 * internal to its stdlib), so its word is a slot in a public `AtomicLongArray` ([StateSlab]) and the handle keeps the slot's index
 * and generation.
 *
 * It is a [CheckedBuffer]: whatever counts references in this word stands in front of a buffer and may be given back.
 */
@OptIn(InternalBufferApi::class)
internal expect abstract class PooledState(
    initial: Int,
    memory: PlatformBuffer,
    lender: Lender,
    turn: Int,
    ownTurn: Int,
) : CheckedBuffer {
    fun loadState(): Int

    fun storeState(value: Int)

    fun casState(
        expected: Int,
        value: Int,
    ): Boolean

    /**
     * The handle will not be used again (its last reference dropped): a platform that keeps the word outside the handle gives the
     * slot back. Reads after it see a freed handle with no references. Called once.
     */
    fun retireState()
}

/** A [CheckedReadBuffer] that is claimed once. Where read-only runs come from the platform (Apple) the claim is a word, as [PooledState]'s: no object beside it. */
@OptIn(InternalBufferApi::class)
internal expect abstract class ClaimedReadBuffer(
    bytes: ReadBuffer,
) : CheckedReadBuffer {
    /** True for the first call and for no other. */
    protected fun claim(): Boolean
}
