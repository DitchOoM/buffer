package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.DEFAULT_NETWORK_BUFFER_SIZE
import com.ditchoom.buffer.pool.ThreadingMode

private const val MAX_ENCODE_BYTES = 1 shl 30 // 1 GiB safety ceiling

// Every unknown-size encode draws its links here; MultiThreaded because chains move between threads.
internal val EncodeLinks: BufferPool =
    BufferPool(ThreadingMode.MultiThreaded, defaultBufferSize = DEFAULT_NETWORK_BUFFER_SIZE.bytes)

private val IdleChains = SlotPool<ChainedWriteBuffer>()

// Chains bounded by the default message budget, which every [encodeOwned] without an explicit budget uses.
private val IdleBudgetedChains = SlotPool<ChainedWriteBuffer>()

private fun acquireChain(): ChainedWriteBuffer = IdleChains.poll() ?: ChainedWriteBuffer(EncodeLinks, maxBytes = MAX_ENCODE_BYTES.bytes)

/** A chain that holds [budget] bytes at most: pooled when it is the default budget, else made for this encode. */
internal fun acquireChain(budget: Int): ChainedWriteBuffer =
    if (budget == DEFAULT_MESSAGE_BUDGET_BYTES) {
        IdleBudgetedChains.poll() ?: ChainedWriteBuffer(EncodeLinks, maxBytes = budget.bytes)
    } else {
        ChainedWriteBuffer(EncodeLinks, maxBytes = budget.bytes)
    }

/** Returns [chain]'s links to the pool and keeps the chain for the next encode. */
internal fun returnChain(chain: ChainedWriteBuffer) {
    chain.release()
    when (chain.maxBytes) {
        MAX_ENCODE_BYTES.bytes -> IdleChains.offer(chain)
        DEFAULT_MESSAGE_BUDGET_BYTES.bytes -> IdleBudgetedChains.offer(chain)
    }
}

/**
 * Encodes [value] once into pooled links and seals them, or returns the chain and throws.
 * Anything the encoder throws escapes after the links are back in the pool.
 */
private fun <T> Encoder<T>.encodeIntoChain(
    value: T,
    context: EncodeContext,
): ChainedWriteBuffer {
    val chain = acquireChain()
    try {
        encode(chain, value, context)
        when (val seal = chain.seal()) {
            is ChainSeal.Fits -> return chain
            is ChainSeal.TooLarge -> throw BufferOverflowException("encoded ${seal.needed} bytes, past the ${seal.max} byte ceiling")
        }
    } catch (
        @Suppress("TooGenericExceptionCaught") failure: Throwable,
    ) {
        returnChain(chain)
        throw failure
    }
}

/**
 * Encodes [value] once into pooled links and returns them as an [EncodedChain] of exactly the
 * encoded size, with no copy into one contiguous buffer. For a transport with a gather write:
 * `sink.writeGathered(chain.buffers())`.
 *
 * Whatever the encoder reports as its size, the value is encoded exactly once. The caller owns the
 * result and closes it to return the links to the pool; an exception from [Encoder.encode] returns
 * them before it escapes. More than 1 GiB is a [BufferOverflowException].
 *
 * @param value the value to encode.
 * @param context encode context threaded to the encoder (default [EncodeContext.Empty]).
 */
public fun <T> Encoder<T>.encodeToChain(
    value: T,
    context: EncodeContext = EncodeContext.Empty,
): EncodedChain = EncodedChain(encodeIntoChain(value, context))

/**
 * Encodes an encoder of unknown size once into pooled links, then copies them once into a buffer
 * of exactly the encoded size from [factory]. Frees that buffer if the copy fails.
 */
internal fun <T> Encoder<T>.encodeUnknownSizeToPlatformBuffer(
    value: T,
    factory: BufferFactory,
    context: EncodeContext,
): PlatformBuffer {
    val chain = encodeIntoChain(value, context)
    try {
        val buffer = factory.allocate((maxOf(chain.position(), 1)).bytes)
        try {
            chain.copyTo(buffer)
            buffer.resetForRead()
            return buffer
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            buffer.freeNativeMemory()
            throw failure
        }
    } finally {
        returnChain(chain)
    }
}

/**
 * One encoded value held as pooled links, [byteCount] bytes in all.
 *
 * - [buffers] lends the links, in order, as the list a gather write takes; [copyTo] and
 *   [toPlatformBuffer] coalesce for a transport without one.
 * - Everything lent is valid until [close], which returns the links to the pool. Closing twice is
 *   harmless; using the chain after [close] is an [IllegalStateException].
 *
 * One owner, one thread at a time.
 */
public class EncodedChain internal constructor(
    chain: ChainedWriteBuffer,
) : AutoCloseable {
    private var lease: Lease = Lease.Held(chain)

    /** The encoded size in bytes. */
    public val byteCount: Int = chain.position()

    /**
     * The links, in order, each a view of its bytes (`position = 0`, `limit = its length`); their
     * concatenation is the encoded value. A fresh list each call; the views are valid until [close].
     */
    public fun buffers(): List<ReadBuffer> {
        val links = ArrayList<ReadBuffer>()
        held().forEachLink { links.add(it.slice()) }
        return links
    }

    /** Copies the encoded bytes into [destination] at its position, advancing it by [byteCount]. */
    public fun copyTo(destination: WriteBuffer) {
        held().copyTo(destination)
    }

    /**
     * The encoded bytes in one buffer of exactly [byteCount] bytes from [factory], positioned for
     * reading. The caller owns it and frees it.
     */
    public fun toPlatformBuffer(factory: BufferFactory = BufferFactory.Default): PlatformBuffer {
        val chain = held()
        val buffer = factory.allocate((maxOf(byteCount, 1)).bytes)
        try {
            chain.copyTo(buffer)
            buffer.resetForRead()
            return buffer
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            buffer.freeNativeMemory()
            throw failure
        }
    }

    /** Returns the links to the pool. */
    override fun close() {
        val current = lease
        if (current is Lease.Held) {
            lease = Lease.Returned
            returnChain(current.chain)
        }
    }

    private fun held(): ChainedWriteBuffer =
        when (val current = lease) {
            is Lease.Held -> current.chain
            Lease.Returned -> throw IllegalStateException("the encoded chain is closed")
        }

    private sealed interface Lease {
        class Held(
            val chain: ChainedWriteBuffer,
        ) : Lease

        object Returned : Lease
    }
}
