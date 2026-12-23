package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.writeInto

/**
 * The parts of one generated `encodeInto` whose size is not known before writing them: each is
 * encoded ahead into its own pooled [ChainedWriteBuffer], so the enclosing frame's size is known
 * before its first byte, and [writeNext] copies them into the frame in the order they were staged.
 *
 * Generated code takes one with [acquire] only when a part could not report an exact size, and
 * returns it with [release] in a `finally`. One owner at a time.
 */
@OptIn(InternalBufferApi::class)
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
        val segments = byteSegmentsOf(chain.sealHandle())
        segments.writeInto(buffer)
        segments.close()
    }

    /** Returns every chain's links and this holder to the pool. */
    fun release() {
        for (i in 0 until staged) chains[i].release()
        staged = 0
        written = 0
        Holders.offer(this)
    }

    @PublishedApi
    internal fun nextChain(byteOrder: ByteOrder): ChainedWriteBuffer {
        val i = staged++
        if (i == chains.size) {
            chains.add(ChainedWriteBuffer(LINKS, byteOrder, compactBelow = ByteCount.ZERO))
        } else if (chains[i].byteOrder != byteOrder) {
            chains[i] = ChainedWriteBuffer(LINKS, byteOrder, compactBelow = ByteCount.ZERO)
        }
        return chains[i]
    }

    companion object {
        private val Holders = SlotPool<StagedParts>()

        /** A holder for one encode, reused from a small lock-free pool when one is free. */
        fun acquire(): StagedParts = Holders.poll() ?: StagedParts()
    }
}

// Staged chains draw their links from the pool every encode shares; their parts are stitched, so they never compact.
private val LINKS: BufferPool get() = BufferPool.io
