package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the range-driven paths allocate beyond the pooled links they borrow: the fit check, continuing into the next link,
 * and the owned and prepared handles.
 */
class CodecRangeAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private var sink = 0L

    /** Fewest bytes per call over 8 rounds: one round can be charged a JIT compile request's own allocation. */
    private inline fun bytesPerCall(block: () -> Long): Long {
        val calls = 1_000
        repeat(20_000) { sink += block() }
        return (1..8).minOf {
            val before = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            for (i in 0 until calls) sink += block()
            (threadBean.getThreadAllocatedBytes(Thread.currentThread().id) - before) / calls
        }
    }

    /** `bytes` filler bytes, the range its author gave; the value is a unit so that nothing here boxes. */
    private class Run(
        private val bytes: Int,
        override val wireSize: WireSize,
    ) : Codec<Unit> {
        override fun encode(
            buffer: WriteBuffer,
            value: Unit,
            context: EncodeContext,
        ) {
            for (i in 0 until bytes) buffer.writeByte(i.toByte())
        }

        override fun decode(
            buffer: ReadBuffer,
            context: DecodeContext,
        ) = Unit
    }

    @Test
    fun theFitCheckAllocatesNothingWhenTheRangeDecidesIt() {
        val target = BufferFactory.managed().allocate(64)
        val fits = Run(16, WireSize.between(8.bytes, 32.bytes))
        val tooBig = Run(16, WireSize.between(100.bytes, 200.bytes))
        val results =
            mapOf(
                "max fits" to
                    bytesPerCall {
                        target.resetForWrite()
                        fits.encodeIfFits(target, Unit).writtenOrThrow().inWholeBytes
                    },
                "min over the room" to
                    bytesPerCall {
                        target.resetForWrite()
                        tooBig.encodeIfFits(target, Unit).fold(written = { 0L }, tooLarge = { min, _ -> min.inWholeBytes })
                    },
            )
        assertEquals(results.keys.associateWith { 0L }, results)
    }

    @Test
    fun continuingIntoTheNextLinkAllocatesNothingInSteadyState() {
        // 40 KB of longs through five 8 KB links of a reused chain: every link is a pooled one.
        val chain = acquireChain(DEFAULT_MESSAGE_BUDGET_BYTES)
        returnChain(chain)
        val perCall =
            bytesPerCall {
                val c = acquireChain(DEFAULT_MESSAGE_BUDGET_BYTES)
                for (i in 0 until 5_000) c.writeLong(i.toLong())
                val written = c.position().toLong()
                c.seal()
                returnChain(c)
                written
            }
        assertEquals(0L, perCall)
    }

    @Test
    fun anOwnedMessageCostsItsHandleWhateverItsLinkCount() {
        val one = Run(100, WireSize.exact(100))
        val five = Run(40_000, WireSize.exact(40_000))
        val small =
            bytesPerCall {
                one
                    .encodeOwned(Unit)
                    .also { it.close() }
                    .size.inWholeBytes
            }
        val large =
            bytesPerCall {
                five
                    .encodeOwned(Unit)
                    .also { it.close() }
                    .size.inWholeBytes
            }
        // A chain's handle also holds its link count (8 bytes with alignment); the five 8 KB links themselves add nothing.
        assertTrue(abs(large - small) <= SPREAD_BYTES, "one link $small bytes, five links $large")
        assertTrue(maxOf(small, large) <= HANDLE_BYTES, "the handle is ${maxOf(small, large)} bytes")
    }

    @Test
    fun aPreparedMessageCostsItsHandlesWhateverItsLinkCountAndCopiesWithoutAllocating() {
        val one = Run(100, WireSize.exact(100))
        val five = Run(40_000, WireSize.exact(40_000))
        val target = BufferFactory.managed().allocate(40_000)
        val small =
            bytesPerCall {
                one
                    .prepare(Unit)
                    .also {
                        target.resetForWrite()
                        it.writeTo(target)
                        it.close()
                    }.size.inWholeBytes
            }
        val large =
            bytesPerCall {
                five
                    .prepare(Unit)
                    .also {
                        target.resetForWrite()
                        it.writeTo(target)
                        it.close()
                    }.size.inWholeBytes
            }
        assertTrue(abs(large - small) <= SPREAD_BYTES, "one link $small bytes, five links $large")
        assertTrue(maxOf(small, large) <= HANDLE_BYTES + PREPARED_BYTES, "the handles are ${maxOf(small, large)} bytes")
    }

    @Test
    fun theMeterSeesAllocation() {
        assertTrue(
            bytesPerCall {
                Run(1, WireSize.exact(1))
                    .wireSize
                    .toString()
                    .length
                    .toLong()
            } > 0,
        )
    }

    private companion object {
        // Encoded + its owner AtomicInt (and Prepared's reference): a handle is what makes a stale reference detectable.
        const val HANDLE_BYTES = 64L
        const val PREPARED_BYTES = 40L

        // Escape analysis may elide part of a handle in one loop and not the other; a link is 8 KB, so any real cost dwarfs this.
        const val SPREAD_BYTES = 24L
    }
}
