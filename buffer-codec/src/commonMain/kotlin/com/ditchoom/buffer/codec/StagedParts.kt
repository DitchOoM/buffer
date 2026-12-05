package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.DEFAULT_NETWORK_BUFFER_SIZE
import com.ditchoom.buffer.pool.ThreadingMode
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * The parts of one generated `encodeInto` whose size is not known before writing them: each is
 * encoded ahead into its own pooled [ChainedWriteBuffer], so the enclosing frame's size is known
 * before its first byte, and [writeNext] copies them into the frame in the order they were staged.
 *
 * Generated code takes one with [acquire] only when a part could not report an exact size, and
 * returns it with [release] in a `finally`. One owner at a time.
 */
class StagedParts private constructor() {
    private val chains = ArrayList<ChainedWriteBuffer>()
    private var staged = 0
    private var written = 0

    /** Encodes [value] with [encoder] ahead of the frame; returns its byte count. */
    fun <T> stage(
        encoder: Encoder<T>,
        value: T,
        context: EncodeContext,
        byteOrder: ByteOrder,
    ): Int = stage(byteOrder) { encoder.encode(it, value, context) }

    /** Runs [write] against a fresh chain in [byteOrder] ahead of the frame; returns the bytes it wrote. */
    inline fun stage(
        byteOrder: ByteOrder,
        write: (WriteBuffer) -> Unit,
    ): Int {
        val chain = nextChain(byteOrder)
        write(chain)
        return chain.position()
    }

    /** Copies the next staged part into [buffer]. */
    fun writeNext(buffer: WriteBuffer) {
        val chain = chains[written++]
        chain.seal()
        chain.copyTo(buffer)
    }

    /** Returns every chain's links and this holder to the pool. */
    fun release() {
        for (i in 0 until staged) chains[i].release()
        staged = 0
        written = 0
        Slots.offer(this)
    }

    @PublishedApi
    internal fun nextChain(byteOrder: ByteOrder): ChainedWriteBuffer {
        val i = staged++
        if (i == chains.size) {
            chains.add(ChainedWriteBuffer(LINKS, byteOrder))
        } else if (chains[i].byteOrder != byteOrder) {
            chains[i] = ChainedWriteBuffer(LINKS, byteOrder)
        }
        return chains[i]
    }

    companion object {
        /** A holder for one encode, reused from a small lock-free pool when one is free. */
        fun acquire(): StagedParts = Slots.poll() ?: StagedParts()
    }

    // A fixed set of slots; a CAS takes or returns a holder, so no node is allocated per hand-off
    // and a holder is never in two slots.
    @OptIn(ExperimentalAtomicApi::class)
    private object Slots {
        private const val SLOT_COUNT = 8
        private val slots = Array(SLOT_COUNT) { AtomicReference<StagedParts?>(null) }

        fun poll(): StagedParts? {
            for (slot in slots) {
                val held = slot.load() ?: continue
                if (slot.compareAndSet(held, null)) return held
            }
            return null
        }

        fun offer(parts: StagedParts) {
            for (slot in slots) {
                if (slot.load() == null && slot.compareAndSet(null, parts)) return
            }
        }
    }
}

// Staged chains draw their links here; MultiThreaded because holders move between threads.
private val LINKS: BufferPool = BufferPool(ThreadingMode.MultiThreaded, defaultBufferSize = DEFAULT_NETWORK_BUFFER_SIZE)
