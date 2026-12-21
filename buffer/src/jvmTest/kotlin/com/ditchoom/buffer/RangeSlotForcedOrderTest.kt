package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The claim protocol of [RangeSlot] driven in the exact orders that matter, each step by hand rather than by chance: claim,
 * a second claimer finding it held, release, reclaim; two threads reaching the lazy create; a block that throws.
 */
class RangeSlotForcedOrderTest {
    private class TestBase(
        buffer: ByteBuffer,
    ) : BaseJvmBuffer(buffer) {
        override fun slice(byteOrder: ByteOrder): PlatformBuffer = throw UnsupportedOperationException()

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): PlatformBuffer = throw UnsupportedOperationException()
    }

    private fun newBase(): BaseJvmBuffer =
        TestBase(
            ByteBuffer.allocateDirect(16).also {
                for (i in 0 until 16) it.put(i, i.toByte())
                it.position(2)
                it.limit(9)
            },
        )

    private fun BaseJvmBuffer.assertUntouched() {
        assertEquals(2, position())
        assertEquals(9, limit())
    }

    private fun fallbacks() = RangeDuplicateFallbacks.count.get()

    @Test
    fun claimSecondClaimerFallsBackReleaseReclaim() {
        val base = newBase()
        val before = fallbacks()
        assertSame(RangeSlot.Unclaimed, base.rangeSlot)

        val first = base.claimRangeDuplicate()
        assertIs<RangeSlot.Reusable>(first)
        assertSame(RangeSlot.Held, base.rangeSlot)

        val second = base.claimRangeDuplicate()
        assertIs<RangeDuplicate.Fresh>(second)
        assertNotSame(first.buffer, second.buffer)
        assertEquals(before + 1, fallbacks(), "the fallback is counted once")

        // A fresh one's release must not touch the first claimant's hold.
        base.releaseRangeDuplicate(second)
        assertSame(RangeSlot.Held, base.rangeSlot)
        assertEquals(before + 1, fallbacks())

        base.releaseRangeDuplicate(first)
        assertSame<Any>(first, base.rangeSlot)

        val again = base.claimRangeDuplicate()
        assertSame<Any>(first, again, "the released duplicate is the one reclaimed")
        assertEquals(before + 1, fallbacks(), "a reclaim of a free duplicate is no fallback")
        assertSame(RangeSlot.Held, base.rangeSlot)
        base.releaseRangeDuplicate(again)
        base.assertUntouched()
    }

    @Test
    fun lazyCreateRaceLeavesExactlyOneStored() {
        for (releaseFirstFirst in listOf(true, false)) {
            val base = newBase()
            val a = base.claimRangeDuplicate() // both arrive while Unclaimed: the exchange lets one create
            val b = base.claimRangeDuplicate()
            assertIs<RangeSlot.Reusable>(a)
            assertIs<RangeDuplicate.Fresh>(b)
            if (releaseFirstFirst) {
                base.releaseRangeDuplicate(a)
                base.releaseRangeDuplicate(b)
            } else {
                base.releaseRangeDuplicate(b)
                base.releaseRangeDuplicate(a)
            }
            assertSame<Any>(a, base.rangeSlot, "the one created duplicate is what is stored, in either release order")
            assertSame<Any>(a, base.claimRangeDuplicate())
        }
    }

    @Test
    fun aClaimerThatWakesInsideAnotherThreadsCopyGetsItsOwnDuplicate() {
        val base = newBase()
        val before = fallbacks()
        val holding = CountDownLatch(1)
        val otherDone = CountDownLatch(1)
        val owner =
            thread {
                base.withRangeDuplicate { dup ->
                    dup.limit(9).position(4)
                    holding.countDown()
                    assertTrue(otherDone.await(30, TimeUnit.SECONDS))
                    // The other thread's whole copy ran meanwhile: this duplicate still points where it was put.
                    assertEquals(4, dup.position())
                    assertEquals(4.toByte(), dup.get())
                }
            }
        assertTrue(holding.await(30, TimeUnit.SECONDS))
        val seen = base.withRangeDuplicate { dup -> dup.limit(12).position(10).let { dup.get() } }
        assertEquals(10.toByte(), seen)
        otherDone.countDown()
        owner.join(30_000)
        assertTrue(!owner.isAlive)
        assertEquals(before + 1, fallbacks())
        assertIs<RangeSlot.Reusable>(base.rangeSlot)
        base.assertUntouched()
    }

    @Test
    fun aBlockThatThrowsStillReleases() {
        val base = newBase()
        val before = fallbacks()
        assertFailsWith<IllegalStateException> { base.withRangeDuplicate { throw IllegalStateException("copy failed") } }
        val stored = base.rangeSlot
        assertIs<RangeSlot.Reusable>(stored)

        // The same duplicate serves the next copy, with no fallback.
        val reused: ByteBuffer = base.withRangeDuplicate { it }
        assertSame(stored.buffer, reused)
        assertEquals(before, fallbacks())

        // A throw on the fresh path leaves the holder's claim alone, and the holder's release restores the slot.
        val held = base.claimRangeDuplicate()
        assertSame(RangeSlot.Held, base.rangeSlot)
        assertFailsWith<IllegalStateException> { base.withRangeDuplicate { throw IllegalStateException("fresh copy failed") } }
        assertSame(RangeSlot.Held, base.rangeSlot)
        base.releaseRangeDuplicate(held)
        assertSame<Any>(held, base.rangeSlot)
        assertEquals(before + 1, fallbacks())
        base.assertUntouched()
    }
}
