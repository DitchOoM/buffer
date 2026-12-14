package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.byteSegmentsOf
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the range-driven paths allocate beyond the pooled links they borrow: the fit check, continuing into the next link,
 * and the owned and prepared handles.
 */
@OptIn(InternalBufferApi::class)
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
        val target = BufferFactory.managed().allocate(64.bytes)
        val fits = Run(16, WireSize.between(8.bytes, 32.bytes))
        val tooBig = Run(16, WireSize.between(100.bytes, 200.bytes))
        // The range cannot decide these: the encode runs, into a scratch chain that counts instead of throwing.
        val ambiguousFits = Run(16, WireSize.between(8.bytes, 200.bytes))
        val ambiguousOverflows = Run(100, WireSize.between(8.bytes, 200.bytes))
        val results =
            mapOf(
                "max fits" to
                    bytesPerCall {
                        target.resetForWrite()
                        fits.encodeIfFits(target, Unit).writtenOrThrow().inWholeBytes
                    },
                "ambiguous, fits" to
                    bytesPerCall {
                        target.resetForWrite()
                        ambiguousFits.encodeIfFits(target, Unit).writtenOrThrow().inWholeBytes
                    },
                "ambiguous, overflows" to
                    bytesPerCall {
                        target.resetForWrite()
                        ambiguousOverflows.encodeIfFits(target, Unit).fold(written = { 0L }, tooLarge = { min, _ -> min.inWholeBytes })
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
        // 160 KB of longs through three 64 KiB io runs of a reused chain: every link is a pooled one.
        val chain = acquireChain(DEFAULT_MESSAGE_BUDGET_BYTES)
        returnChain(chain)
        val perCall =
            bytesPerCall {
                val c = acquireChain(DEFAULT_MESSAGE_BUDGET_BYTES)
                for (i in 0 until 20_000) c.writeLong(i.toLong())
                val written = c.position().toLong()
                byteSegmentsOf(c.sealHandle()).close()
                returnChain(c)
                written
            }
        assertEquals(0L, perCall)
    }

    @Test
    fun anOwnedMessageAllocatesNothingWhateverItsRunCount() {
        val one = Run(100, WireSize.exact(100.bytes))
        val five = Run(150_000, WireSize.exact(150_000.bytes))
        val small =
            bytesPerCall {
                one.encodeOwned(Unit).use { it.size.inWholeBytes }
            }
        val large =
            bytesPerCall {
                five.encodeOwned(Unit).use { it.size.inWholeBytes }
            }
        assertEquals(0L, small, "one run")
        assertEquals(0L, large, "three runs")
    }

    @Test
    fun aPreparedMessageAllocatesNothingAndCopiesWithoutAllocating() {
        val one = Run(100, WireSize.exact(100.bytes))
        val five = Run(150_000, WireSize.exact(150_000.bytes))
        val target = BufferFactory.managed().allocate(150_000.bytes)
        val small =
            bytesPerCall {
                one.prepare(Unit).use {
                    target.resetForWrite()
                    it.writeTo(target)
                    it.size.inWholeBytes
                }
            }
        val large =
            bytesPerCall {
                five.prepare(Unit).use {
                    target.resetForWrite()
                    it.writeTo(target)
                    it.size.inWholeBytes
                }
            }
        assertEquals(0L, small, "one run")
        assertEquals(0L, large, "three runs")
    }

    @Test
    fun theMeterSeesAllocation() {
        assertTrue(
            bytesPerCall {
                Run(1, WireSize.exact(1.bytes))
                    .wireSize
                    .toString()
                    .length
                    .toLong()
            } > 0,
        )
    }
}
