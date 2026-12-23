@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.HELD_COMPACT_BELOW
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.writeInto

private const val MAX_ENCODE_BYTES = 1 shl 30 // 1 GiB safety ceiling

// Chains over [BufferPool.io], which every encode uses unless [encodeToSegments] is given another pool.
private val IdleChains = SlotPool<ChainedWriteBuffer>()

// Chains bounded by the default message budget, which every [encodeOwned] without an explicit budget uses. The value
// is held, so sealing compacts a small one.
private val IdleBudgetedChains = SlotPool<ChainedWriteBuffer>()

// Chains whose value is copied out and dropped inside one call: sealing never compacts them (nothing is held).
private val IdleScratchChains = SlotPool<ChainedWriteBuffer>()

/** A scratch chain at the default budget that does not compact at seal, for a value read once and dropped. */
internal fun acquireScratchChain(): ChainedWriteBuffer =
    IdleScratchChains.poll()
        ?: ChainedWriteBuffer(BufferPool.io, maxBytes = DEFAULT_MESSAGE_BUDGET_BYTES.bytes, compactBelow = ByteCount.ZERO)

internal fun returnScratchChain(chain: ChainedWriteBuffer) {
    chain.release()
    IdleScratchChains.offer(chain)
}

private fun acquireChain(pool: BufferPool): ChainedWriteBuffer =
    (if (pool === BufferPool.io) IdleChains.poll() else null)
        ?: ChainedWriteBuffer(pool, maxBytes = MAX_ENCODE_BYTES.bytes)

private fun heldChain(budget: Int) = ChainedWriteBuffer(BufferPool.io, maxBytes = budget.bytes, compactBelow = HELD_COMPACT_BELOW)

/** A chain that holds [budget] bytes at most: pooled when it is the default budget, else made for this encode. */
internal fun acquireChain(budget: Int): ChainedWriteBuffer =
    if (budget == DEFAULT_MESSAGE_BUDGET_BYTES) {
        IdleBudgetedChains.poll() ?: heldChain(budget)
    } else {
        heldChain(budget)
    }

/** Returns [chain]'s links to the pool (none, once it has been sealed) and keeps the chain for the next encode. */
internal fun returnChain(chain: ChainedWriteBuffer) = returnChain(chain, BufferPool.io)

private fun returnChain(
    chain: ChainedWriteBuffer,
    pool: BufferPool,
) {
    chain.release()
    if (pool !== BufferPool.io) return
    when (chain.maxBytes) {
        MAX_ENCODE_BYTES.bytes -> IdleChains.offer(chain)
        DEFAULT_MESSAGE_BUDGET_BYTES.bytes -> IdleBudgetedChains.offer(chain)
    }
}

/**
 * Encodes [value] once into runs of [pool] and seals them, or returns the chain and throws.
 * Anything the encoder throws escapes after the links are back in the pool.
 */
internal fun <T> Encoder<T>.encodeIntoSegments(
    value: T,
    context: EncodeContext,
    pool: BufferPool,
): ByteSegments {
    val chain = acquireChain(pool)
    try {
        encode(chain, value, context)
        val handle = chain.sealHandle()
        if (handle < 0L) throw BufferOverflowException("encoded ${-handle} bytes, past the $MAX_ENCODE_BYTES byte ceiling")
        return byteSegmentsOf(handle)
    } finally {
        returnChain(chain, pool)
    }
}

/**
 * Encodes [value] once into runs of [pool] (default [BufferPool.io]) and returns them as [ByteSegments] of exactly the
 * encoded size, with no copy into one contiguous buffer. The caller owns the result: hand it to a transport that takes
 * it over, or [ByteSegments.close] it. Replaces `encodeToChain` and `EncodedChain`.
 *
 * Whatever the encoder reports as its size, the value is encoded exactly once. An exception from [Encoder.encode]
 * returns the links before it escapes. More than 1 GiB is a [BufferOverflowException]. Allocates nothing once warm.
 *
 * @param value the value to encode.
 * @param context encode context threaded to the encoder (default [EncodeContext.Empty]).
 * @param pool where the runs come from; the segments must be closed on a thread the pool allows.
 */
public fun <T> Encoder<T>.encodeToSegments(
    value: T,
    context: EncodeContext = EncodeContext.Empty,
    pool: BufferPool = BufferPool.io,
): ByteSegments = encodeIntoSegments(value, context, pool)

/**
 * Encodes an encoder of unknown size once into pooled links, then copies them once into a buffer
 * of exactly the encoded size from [factory]. Frees that buffer if the copy fails.
 */
internal fun <T> Encoder<T>.encodeUnknownSizeToPlatformBuffer(
    value: T,
    factory: BufferFactory,
    context: EncodeContext,
): PlatformBuffer {
    val segments = encodeIntoSegments(value, context, BufferPool.io)
    try {
        val buffer = factory.allocate(maxOf(segments.size.toIntOrThrow(), 1).bytes)
        try {
            segments.writeInto(buffer)
            buffer.resetForRead()
            return buffer
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            buffer.freeNativeMemory()
            throw failure
        }
    } finally {
        segments.close()
    }
}
