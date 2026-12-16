package com.ditchoom.buffer.pool

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer

/** How many runs of one size [BufferPool.io] has handed out and not had back. */
@InternalBufferApi
class RunsOut internal constructor(
    val runSize: Int,
    val out: Int,
)

/**
 * The runs of [BufferPool.io] that are out, per size class, read from the pool's own counters: nothing is recorded on the
 * take or give-back path for it. Idle runs (warm, waiting for the next taker) are not out.
 */
@InternalBufferApi
fun sharedPoolRunsOut(): List<RunsOut> = IoBufferPool.shared.runsOutBySize().map { (size, out) -> RunsOut(size, out) }

/**
 * Whether this buffer holds a reference that must be released for its pool to get the memory back: a pool-acquired chunk or
 * a slice of one. A slice of an ordinary buffer holds none, and releasing it does nothing.
 */
@InternalBufferApi
fun ReadBuffer.holdsPoolReference(): Boolean = this is PooledBuffer || this is TrackedSlice
