package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.ForeignRelease
import com.ditchoom.buffer.pool.HELD_COMPACT_BELOW
import com.ditchoom.buffer.pool.IoBufferPool
import com.ditchoom.buffer.pool.KeptCredit
import com.ditchoom.buffer.pool.RunKind
import com.ditchoom.buffer.pool.RunRelease
import com.ditchoom.buffer.pool.SegmentTable
import com.ditchoom.buffer.pool.SegmentsGone
import com.ditchoom.buffer.pool.SlabHookApi
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.byteSegmentsOfRun
import com.ditchoom.buffer.pool.forEachRunAt
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.pool.retainedBytesOf
import com.ditchoom.buffer.pool.runCountOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * [ByteSegments]: sealed bytes held by one handle. Every test ends with the open-handle count where it started: a
 * leaked handle keeps its runs out of the pool.
 */
@OptIn(InternalBufferApi::class, SlabHookApi::class)
class ByteSegmentsTests {
    private fun smallPool() = BufferPool(maxPoolSize = 64, defaultBufferSize = 16.bytes)

    private fun sealed(
        pool: BufferPool,
        count: Int,
        offset: Int = 0,
    ): ByteSegments {
        val chain = ChainedWriteBuffer(pool)
        repeat(count) { chain.writeByte((it + offset).toByte()) }
        return (chain.seal() as ChainSeal.Fits).segments
    }

    private fun ByteSegments.bytes(): ByteArray {
        val out = ArrayList<Byte>()
        forEachRun { run -> while (run.hasRemaining()) out += run.readByte() }
        return out.toByteArray()
    }

    private fun foreign(
        length: Int,
        release: (ReadBuffer) -> Unit,
    ): ByteSegments {
        val buffer = BufferFactory.managed().allocate(length.bytes)
        repeat(length) { buffer.writeByte(it.toByte()) }
        buffer.resetForRead()
        val handle = SegmentTable.begin()
        val slot = SegmentTable.slotOf(handle)
        slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease(release))), 0, length)
        return byteSegmentsOf(handle)
    }

    @Test
    fun theBytesAreTheValueAcrossRuns() {
        val open = openSegmentCount()
        val segments = sealed(smallPool(), 100)
        assertEquals(100.bytes, segments.size)
        assertTrue(segments.runCountOf() > 1)
        assertContentEquals(ByteArray(100) { it.toByte() }, segments.bytes())
        assertEquals(open + 1, openSegmentCount())
        segments.close()
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun closeReturnsEveryLinkOnceHoweverOftenItIsCalled() {
        val pool = smallPool()
        val segments = sealed(pool, 40)
        assertEquals(0, pool.stats().currentPoolSize)
        segments.close()
        segments.close()
        assertEquals(3, pool.stats().currentPoolSize)
        assertFailsWith<SegmentsGone> { segments.size }
        assertFailsWith<SegmentsGone> { segments.forEachRun { } }
        assertFailsWith<SegmentsGone> { segments.share() }
    }

    @Test
    fun aStaleHandleAfterItsSlotWasReusedThrowsAndCannotTouchTheNewOwner() {
        val open = openSegmentCount()
        val pool = smallPool()
        val stale = sealed(pool, 10, offset = 1)
        stale.close()
        // The freed slot is the first one the next seal is given, under a new generation.
        val reused = sealed(pool, 20, offset = 100)
        assertNotEquals(handleOf(stale), handleOf(reused))
        assertFailsWith<SegmentsGone> { stale.size }
        assertFailsWith<SegmentsGone> { stale.forEachRun { } }
        assertFailsWith<SegmentsGone> { stale.share() }
        assertFailsWith<SegmentsGone> { stale.giveAway() }
        stale.close() // does nothing to the message that reused the slot
        assertEquals(20.bytes, reused.size)
        assertContentEquals(ByteArray(20) { (it + 100).toByte() }, reused.bytes())
        reused.close()
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun aZeroHandleIsNeverValid() {
        sealed(smallPool(), 1).close() // make sure the table has a first slot
        assertFailsWith<SegmentsGone> { byteSegmentsOf(0L).size }
    }

    @Test
    fun givingAwayKillsTheOldHandleAtTheCallAndLeavesTheRunsWithTheNewOne() {
        val open = openSegmentCount()
        val pool = smallPool()
        val first = sealed(pool, 40)
        val second = first.giveAway()
        assertFailsWith<SegmentsGone> { first.size }
        assertFailsWith<SegmentsGone> { first.giveAway() }
        first.close() // a stale close of a given-away handle frees nothing
        assertEquals(0, pool.stats().currentPoolSize)
        assertContentEquals(ByteArray(40) { it.toByte() }, second.bytes())
        assertEquals(open + 1, openSegmentCount(), "a give-away is not a new handle")
        second.close()
        assertEquals(3, pool.stats().currentPoolSize)
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun aSharedHandleReadsTheSameBytesAndTheLastCloseReturnsTheRuns() {
        val open = openSegmentCount()
        val pool = smallPool()
        val a = sealed(pool, 40)
        val b = a.share()
        assertNotEquals(handleOf(a), handleOf(b))
        assertEquals(open + 2, openSegmentCount())
        assertContentEquals(a.bytes(), b.bytes())
        assertContentEquals(ByteArray(40) { it.toByte() }, b.bytes())
        a.close()
        assertEquals(0, pool.stats().currentPoolSize, "b still holds every run")
        assertContentEquals(ByteArray(40) { it.toByte() }, b.bytes())
        assertEquals(40.bytes, b.size)
        b.close()
        assertEquals(3, pool.stats().currentPoolSize, "each link went back once")
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun sharedRunsAreLentAsIndependentViews() {
        val a = sealed(smallPool(), 40)
        val b = a.share()
        a.forEachRun { outer ->
            val position = outer.position()
            val remaining = outer.remaining()
            val first = outer.get(position)
            b.forEachRun { inner -> inner.position(inner.limit()) } // b's walk moves only b's own views
            assertEquals(position, outer.position())
            assertEquals(remaining, outer.remaining())
            assertEquals(first, outer.get(position))
        }
        assertContentEquals(ByteArray(40) { it.toByte() }, a.bytes())
        assertContentEquals(ByteArray(40) { it.toByte() }, b.bytes())
        a.close()
        b.close()
    }

    @Test
    fun aSharedHandleSharedAgainStillReleasesEachRunOnce() {
        val pool = smallPool()
        val a = sealed(pool, 40)
        val b = a.share()
        val c = b.share()
        a.close()
        b.close()
        assertEquals(0, pool.stats().currentPoolSize)
        c.close()
        assertEquals(3, pool.stats().currentPoolSize)
    }

    @Test
    fun aForeignRunReleasesThroughItsOwnKindOnceAfterTheLastHandle() {
        var released = 0
        val a = foreign(30) { released++ }
        val b = a.share()
        a.close()
        assertEquals(0, released)
        b.close()
        b.close()
        assertEquals(1, released)
    }

    @Test
    fun aKeptRunPaysItsCreditOnceWhenTheLastHandleCloses() {
        var paid = 0
        val buffer = BufferFactory.managed().allocate(8.bytes)
        repeat(8) { buffer.writeByte(it.toByte()) }
        buffer.resetForRead()
        val handle = SegmentTable.begin()
        val slot = SegmentTable.slotOf(handle)
        slot.run(slot.link(buffer, RunKind.Kept(KeptCredit { paid++ })), 0, 8)
        val a = byteSegmentsOf(handle)
        val b = a.share()
        a.close()
        assertEquals(0, paid)
        b.close()
        assertEquals(1, paid)
    }

    @Test
    fun anEmptyValueSealsToAnEmptyHandle() {
        val open = openSegmentCount()
        val segments = (ChainedWriteBuffer(smallPool()).seal() as ChainSeal.Fits).segments
        assertEquals(0.bytes, segments.size)
        var runs = 0
        segments.forEachRun { runs++ }
        assertEquals(0, runs)
        segments.close()
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun aTooLargeSealKeepsNothingAndMakesNoHandle() {
        val open = openSegmentCount()
        val pool = smallPool()
        val chain = ChainedWriteBuffer(pool, maxBytes = 20.bytes)
        repeat(100) { chain.writeByte(1) }
        assertTrue(chain.seal() is ChainSeal.TooLarge)
        assertEquals(open, openSegmentCount())
        assertEquals(pool.stats().poolMisses.toInt(), pool.stats().currentPoolSize)
    }

    @Test
    fun theChainDefaultsToTheIoPoolAndItsRunsAreSlabRuns() {
        val chain = ChainedWriteBuffer()
        repeat(100) { chain.writeByte(it.toByte()) }
        val segments = (chain.seal() as ChainSeal.Fits).segments
        var inSlab = 0
        var foreign = 0
        var length = 0
        segments.forEachRunAt(
            inSlab = { slab, offset, runLength ->
                inSlab++
                length += runLength
                assertTrue(offset >= 0 && offset + runLength <= slab.size.inWholeBytes)
            },
            foreign = { foreign++ },
        )
        assertEquals(1, inSlab)
        assertEquals(0, foreign)
        assertEquals(100, length)
        segments.close()
    }

    @Test
    fun aSmallValueIsCopiedIntoASmallRunAndTheBigRunGoesBack() {
        val open = openSegmentCount()
        val pool = IoBufferPool()
        val chain = ChainedWriteBuffer(pool, compactBelow = HELD_COMPACT_BELOW)
        repeat(300) { chain.writeByte(it.toByte()) }
        val segments = byteSegmentsOf(chain.sealHandle())
        assertEquals(300L, segments.size.inWholeBytes)
        assertEquals(1024L, segments.retainedBytesOf(), "300 B sit in the 1 KiB class, not in a 64 KiB run")
        assertEquals(IoBufferPool.RUNS_PER_SLAB, pool.stats().currentPoolSize, "the big run went back at seal")
        var runs = 0
        var at = 0
        segments.forEachRun {
            runs++
            assertEquals(300, it.remaining())
            while (it.hasRemaining()) assertEquals((at++).toByte(), it.readByte())
        }
        assertEquals(1, runs)
        assertEquals(300, at)
        segments.close()
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun anExpectedSizeStartsTheValueInASmallRunWithNoCopyAndNoBigRun() {
        val pool = IoBufferPool()
        val chain = ChainedWriteBuffer(pool)
        chain.expectBytes(300)
        repeat(300) { chain.writeByte(it.toByte()) }
        val segments = byteSegmentsOf(chain.sealHandle())
        assertEquals(1024L, segments.retainedBytesOf())
        assertEquals(0, pool.stats().currentPoolSize + pool.stats().totalAllocations.toInt(), "the 64 KiB class was never touched")
        var at = 0
        segments.forEachRun { while (it.hasRemaining()) assertEquals((at++).toByte(), it.readByte()) }
        assertEquals(300, at)
        segments.close()
    }

    @Test
    fun aValueLongerThanItsExpectedSizeContinuesInFullRunsAndIsIntact() {
        val chain = ChainedWriteBuffer(IoBufferPool())
        chain.expectBytes(100)
        repeat(70_000) { chain.writeByte((it % 251).toByte()) }
        val segments = byteSegmentsOf(chain.sealHandle())
        assertEquals(70_000L, segments.size.inWholeBytes)
        var at = 0
        segments.forEachRun { while (it.hasRemaining()) assertEquals(((at++) % 251).toByte(), it.readByte()) }
        assertEquals(70_000, at)
        segments.close()
        val again = ChainedWriteBuffer(IoBufferPool())
        repeat(10) { again.writeByte(1) } // the hint was for one value: the next starts in a full run
        byteSegmentsOf(again.sealHandle()).also {
            assertEquals(64L * 1024, it.retainedBytesOf())
            it.close()
        }
    }

    @Test
    fun aValueSplitIntoSeveralRunsIsCompactedIntoOneInOrder() {
        val chain = ChainedWriteBuffer(IoBufferPool(), compactBelow = HELD_COMPACT_BELOW)
        chain.gapCloseLimit = 50 // a gap with more than 50 bytes on each side splits the link into two runs
        repeat(60) { chain.writeByte(7) }
        val inner = chain.reserve(4)
        repeat(100) { chain.writeByte(it.toByte()) }
        chain.settle(inner, 1) { it.writeByte(100) }
        val segments = byteSegmentsOf(chain.sealHandle())
        assertEquals(1, segments.runCountOf())
        assertEquals(256L, segments.retainedBytesOf())
        val seen = ArrayList<Int>()
        segments.forEachRun { while (it.hasRemaining()) seen += it.readByte().toInt() }
        assertEquals(List(60) { 7 } + listOf(100) + List(100) { it }, seen)
        segments.close()
    }

    @Test
    fun everyClassHoldsItsLargestValueAndAValuePastThemAllStaysInItsRun() {
        for ((size, held) in listOf(1 to 256L, 256 to 256L, 257 to 1024L, 1024 to 1024L, 4096 to 4096L, 16384 to 16384L)) {
            val chain = ChainedWriteBuffer(IoBufferPool(), compactBelow = 64.KiB)
            repeat(size) { chain.writeByte(it.toByte()) }
            val segments = byteSegmentsOf(chain.sealHandle())
            assertEquals(held, segments.retainedBytesOf(), "$size B")
            var at = 0
            segments.forEachRun { while (it.hasRemaining()) assertEquals((at++).toByte(), it.readByte()) }
            assertEquals(size, at)
            segments.close()
        }
        val past = ChainedWriteBuffer(IoBufferPool(), compactBelow = 64.KiB)
        repeat(16385) { past.writeByte(1) }
        byteSegmentsOf(past.sealHandle()).also {
            assertEquals(64L * 1024, it.retainedBytesOf(), "no class holds it: it keeps its run")
            it.close()
        }
    }

    @Test
    fun aValueOverTheThresholdOrInRunsOfItsOwnSizeIsNotCopied() {
        val over = ChainedWriteBuffer(IoBufferPool(), compactBelow = 100.bytes)
        repeat(101) { over.writeByte(1) }
        byteSegmentsOf(over.sealHandle()).also {
            assertEquals(64L * 1024, it.retainedBytesOf())
            it.close()
        }
        val snug = ChainedWriteBuffer(IoBufferPool(runSize = 512, runsPerSlab = 4), compactBelow = 8.KiB)
        repeat(400) { snug.writeByte(1) } // a 512 B run holds 400 B: under twice the value, so no copy
        byteSegmentsOf(snug.sealHandle()).also {
            assertEquals(512L, it.retainedBytesOf())
            it.close()
        }
        val private = ChainedWriteBuffer(BufferPool(defaultBufferSize = 64.KiB), compactBelow = 8.KiB)
        repeat(100) { private.writeByte(1) } // only the io pool has small classes
        byteSegmentsOf(private.sealHandle()).also {
            assertEquals(64L * 1024, it.retainedBytesOf())
            it.close()
        }
    }

    @Test
    fun aRunOfAnotherPoolIsForeignToTheSlabs() {
        val segments = sealed(smallPool(), 40)
        var inSlab = 0
        var foreign = 0
        segments.forEachRunAt(inSlab = { _, _, _ -> inSlab++ }, foreign = { foreign++ })
        assertEquals(0, inSlab)
        assertEquals(3, foreign)
        segments.close()
    }

    @Test
    fun manyHandlesHeldAtOnceAreEachTheirOwnValue() {
        val open = openSegmentCount()
        val pool = smallPool()
        val held = List(200) { sealed(pool, it % 40, offset = it) }
        held.forEachIndexed { i, segments ->
            assertEquals((i % 40).bytes, segments.size)
            assertContentEquals(ByteArray(i % 40) { (it + i).toByte() }, segments.bytes())
        }
        held.forEach { it.close() }
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun aRunLentWithAReleaseIsTheBufferItselfAndGoesBackOnce() {
        val open = openSegmentCount()
        val lent = BufferFactory.Default.allocate(8.bytes)
        repeat(8) { lent.writeByte(it.toByte()) }
        lent.resetForRead()
        lent.position(2)
        val back = mutableListOf<ReadBuffer>()
        val release = RunRelease { back.add(it) }
        val segments = byteSegmentsOfRun(lent, release)
        assertEquals(6L, segments.size.inWholeBytes)
        segments.forEachRun { assertTrue(it === lent, "the lent buffer itself, no wrapper: its fast copy paths stay") }
        val shared = segments.share()
        segments.close()
        assertEquals(0, back.size, "a share still reads it")
        shared.close()
        assertEquals(listOf<ReadBuffer>(lent), back, "released once, with the buffer that was lent")
        assertEquals(open, openSegmentCount())
    }
}
