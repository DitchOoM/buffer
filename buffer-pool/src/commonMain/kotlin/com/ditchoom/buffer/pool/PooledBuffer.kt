package com.ditchoom.buffer.pool

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.PlatformBuffer

/**
 * A buffer wrapper that returns its inner buffer to a pool when all references are released.
 *
 * Created by [BufferPool.acquire] to make pool-acquired buffers transparent.
 *
 * Uses reference counting to track outstanding slices. The inner buffer is returned
 * to the pool only when the chunk itself AND all slices created from it are released.
 * This prevents the pool from reusing memory that is still referenced by slices.
 *
 * All read/write operations throw [IllegalStateException] after [freeNativeMemory] is called,
 * preventing use-after-free bugs where the inner buffer may have been reused by another caller.
 *
 * That holds on the thread that called it and on any thread that learned of the call (a channel, a lock, a join orders the
 * two). A use on another thread that races the call is a bug in the caller, which this check does not promise to catch: it
 * could always come between the check and the access.
 *
 * One is made per acquire, so it holds no field that another one answers: the generation, whether the count is atomic and whether the
 * memory was taken back are its turn ([turnOf]), and a run of the io pool names its pool. Its lender never ends a turn: this handle ends by
 * its own hand ([end]), its slices with its turn.
 */
@OptIn(InternalBufferApi::class)
internal class PooledBuffer private constructor(
    memory: PlatformBuffer,
    /** The [IoRun] the memory belongs to, or the [PoolLender] of the pool it goes back to. */
    origin: Lender,
    turnOfSlices: Int,
) : PooledState(
        1, // the chunk reference in StreamProcessor
        memory,
        origin,
        origin.turn,
        turnOfSlices,
    ) {
    constructor(inner: PlatformBuffer, pool: PoolLender, generation: Int) : this(
        // A run's own check is this handle's too, so it is not asked twice.
        if (inner is IoRun) inner.live() else inner,
        if (inner is IoRun) inner else pool,
        turnOf(generation, pool.pool.threadingMode == ThreadingMode.MultiThreaded),
    )

    /** What the pool gave: asked for when it goes back, not when it is read. */
    internal val inner: PlatformBuffer get() = lender as? IoRun ?: memory

    internal val pool: BufferPool get() = (lender as? IoRun)?.pool?.front ?: (lender as PoolLender).pool

    /** One value per handout, 29 bits of the count its pool keeps. */
    override val generation: Int get() = turn ushr TURN_FLAGS

    /** The turn a slice of this handle is lent in: the one before [takeBack], also when that has just happened on another thread. */
    internal val turnOfSlices: Int get() = turn and TURN_ENDED.inv()

    /**
     * Whether this chunk's references may be taken and dropped from more than one thread.
     *
     * Atomic reference counting is **not free**: on x86_64 it measured ~33% slower on the
     * slice/read/release path (70.4M -> 47.5M ops/s, medians over three alternating rounds), and
     * neither a CAS retry loop nor a single fetch-and-add avoided that — the cost is the atomic
     * RMW itself, not the choice of primitive. On ARM64 (LSE) it was free. So the count is atomic
     * exactly when correctness requires it and plain otherwise, rather than everywhere or nowhere.
     *
     * `SingleThreaded` is [BufferPool]'s default and the single-consumer hot path; it keeps the
     * plain counter and is unchanged. `MultiThreaded` pools — the ones a buffer shared and
     * released across more than one thread or coroutine must come from — pay for the safety they
     * actually need.
     *
     * `internal` rather than private: [TrackedSlice] makes the same atomic-exactly-when-needed
     * choice for its own released flag, and it must make it the same way this does — a slice whose
     * guard is plain while its parent's is atomic is a lost update waiting to happen.
     */
    internal val shared: Boolean get() = turn and TURN_SHARED != 0

    // The reference count (low 30 bits) and the freed flag (bit 30) are ONE word, kept in this object ([PooledState]):
    // no counter objects beside the handle. A `SingleThreaded` pool's handle writes it with plain stores, a
    // `MultiThreaded` pool's with compare-and-set; the counting and the freed guard are as they were when each was its own field.

    // The check before every operation ([live]) reads plain fields, written before the count is touched, not [loadState]: a volatile read
    // there cost a byte loop on the JVM 10 to 30 times its speed. A use that comes after [freeNativeMemory], on the freeing thread or on
    // one that learned of it, is refused. One that races it is refused once the thread sees the write; it was never safe, because the free
    // could always land between the check and the access.
    //
    // This handle ends itself ([end]); its slices go on until the pool takes the memory back over their heads ([takeBack], [endTurn]).

    override fun refuse(): Nothing = throw IllegalStateException("Buffer has been freed and returned to pool")

    // The position is the pool's buffer's own: it answers in this handle's time only.
    override fun position(): Int = live().position()

    override fun limit(): Int = live().limit()

    override fun remaining(): Int = live().remaining()

    override fun hasRemaining(): Boolean = live().hasRemaining()

    internal fun addRef() {
        if (!shared) {
            storeState(loadState() + 1)
            return
        }
        // Resurrection from zero is refused: it would hand out a slice onto storage another
        // acquirer already owns. Increment-if-nonzero, not increment-then-undo: the undo published a
        // transient count that a concurrent addRef() could read as a live reference and accept, so
        // the refusal leaked exactly the reference it existed to prevent. Lincheck's counterexample
        // (PooledBufferLincheckTest): both callers race addRef() on a fully released chunk; one
        // increments 0 -> 1 and is descheduled before undoing, the second reads `previous == 1`,
        // passes this guard and returns normally, and the count is left at 1 so the next
        // releaseRef() hands `inner` back to the pool a second time — #374's double release by
        // another route. A CAS loop never makes a rejected reference visible, and costs the same:
        // the measurement in [shared] found the atomic RMW itself to be the expense, with a retry
        // loop and a single fetch-and-add indistinguishable.
        while (true) {
            val current = loadState()
            if (current and STATE_REFS == 0) {
                throw IllegalStateException("PooledBuffer.addRef() after the last reference was released")
            }
            if (casState(current, current + 1)) return
        }
    }

    internal fun releaseRef() {
        val remaining =
            if (shared) {
                // A decrement below zero is refused and leaves the count where it was.
                var left: Int
                while (true) {
                    val current = loadState()
                    if (current and STATE_REFS == 0 && wasTakenBack(current)) return
                    check(current and STATE_REFS != 0) { OVER_RELEASED }
                    if (casState(current, current - 1)) {
                        left = (current and STATE_REFS) - 1
                        break
                    }
                }
                left
            } else {
                val current = loadState()
                if (current and STATE_REFS == 0 && wasTakenBack(current)) return
                check(current and STATE_REFS != 0) { OVER_RELEASED }
                storeState(current - 1)
                (current and STATE_REFS) - 1
            }
        // Exactly one caller observes the 1 -> 0 transition, so the chunk is returned once.
        if (remaining == 0) {
            pool.release(inner)
            retireState() // the word's slot goes back (Kotlin/Native); a late use of this handle reads freed
        }
    }

    /** A slice given back after [takeBack] holds nothing. Where the word lives in a slab it may be retired already, then the flag says it. */
    private fun wasTakenBack(state: Int): Boolean = state and STATE_TAKEN_BACK != 0 || turn and TURN_ENDED != 0

    /**
     * For [BufferPool.release]: the memory goes back now, whoever still holds a slice. Gives the raw buffer to the one caller
     * that ends this handle, null to any other and after a [freeNativeMemory] (the slices' last reference returns it then).
     * From here on the handle and every slice of it are refused.
     */
    internal fun takeBack(): PlatformBuffer? {
        end()
        while (true) {
            val current = loadState()
            if (current and STATE_FREED != 0) return null
            if (!shared) {
                storeState(STATE_FREED or STATE_TAKEN_BACK)
                break
            }
            if (casState(current, STATE_FREED or STATE_TAKEN_BACK)) break
        }
        endTurn()
        retireState()
        return inner
    }

    override fun freeNativeMemory() {
        end() // also for a caller that loses the claim below: its own later use has to be refused
        // Claim the free before acting on it: exactly one caller sees the flag go up, and only that caller drops the reference.
        val claimed =
            if (shared) {
                var won: Boolean
                while (true) {
                    val current = loadState()
                    if (current and STATE_FREED != 0) {
                        won = false
                        break
                    }
                    if (casState(current, current or STATE_FREED)) {
                        won = true
                        break
                    }
                }
                won
            } else {
                val current = loadState()
                (current and STATE_FREED == 0).also { if (it) storeState(current or STATE_FREED) }
            }
        if (claimed) releaseRef()
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        live()
        addRef()
        return TrackedSlice(memory.slice(byteOrder), this)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        live()
        addRef()
        // The range is checked by the inner slice: a bad one must leave the reference count where it was.
        val view =
            try {
                memory.slice(offset, length, byteOrder)
            } catch (e: Throwable) {
                releaseRef()
                throw e
            }
        return TrackedSlice(view, this)
    }

    fun close() {
        freeNativeMemory()
    }
}

/** Taken back: what [Lender.endTurn] adds, once, to a turn that starts even. */
private const val TURN_ENDED = 1

/** The count is written by more than one thread. */
private const val TURN_SHARED = 2
private const val TURN_FLAGS = 2

/** The first turn of a handout: never negative, so never the turn of something that ended. */
private fun turnOf(
    generation: Int,
    shared: Boolean,
): Int = ((generation shl TURN_FLAGS) and Int.MAX_VALUE) or if (shared) TURN_SHARED else 0

/** The freed flag, above the 30 bits that count references. */
private const val STATE_FREED = 1 shl 30
private const val STATE_REFS = STATE_FREED - 1
private const val STATE_TAKEN_BACK = 1 shl 31
private const val OVER_RELEASED = "PooledBuffer.releaseRef() called more times than it was retained"

/** The pool as the lender of its handles, one object for all of them. Its turn never moves, and nobody writes beside it. */
@OptIn(InternalBufferApi::class)
internal class PoolLender(
    val pool: BufferPool,
) : Lender()
