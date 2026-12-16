@file:Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ForeignRelease
import com.ditchoom.buffer.pool.RunKind
import com.ditchoom.buffer.pool.SegmentTable
import com.ditchoom.buffer.pool.SegmentsGone
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentCount
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull

/**
 * The cross-thread cases of the [ByteSegments] handle with the order forced: a close from a thread other than the
 * opener, the slot and link that close freed taken by the next open, a stale handle used against the new owner, and two
 * threads racing one close. Each step of a forced order runs on a thread of its own, joined to the next by a deferred, so
 * the order does not depend on timing. (JS has one thread: the same orders run, in turn.)
 */
@OptIn(InternalBufferApi::class, ExperimentalAtomicApi::class)
class ByteSegmentsCrossThreadTests {
    private fun open(
        length: Int,
        releases: AtomicInt,
    ): ByteSegments {
        val buffer = BufferFactory.managed().allocate(length.bytes)
        repeat(length) { buffer.writeByte(it.toByte()) }
        buffer.resetForRead()
        val handle = SegmentTable.begin()
        val slot = SegmentTable.slotOf(handle)
        slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease { val _ = releases.fetchAndAdd(1) })), 0, length)
        return byteSegmentsOf(handle)
    }

    private fun ByteSegments.sum(): Int {
        var sum = 0
        forEachRun { run -> while (run.hasRemaining()) sum += run.readByte() }
        return sum
    }

    private fun slotOf(segments: ByteSegments): Long = handleOf(segments) ushr 36

    @Test
    fun aCloseFromAnotherThreadFreesTheSlotAndTheNextOpenReadsItsOwnBytes() =
        runTest {
            val baseline = openSegmentCount()
            val firstReleases = AtomicInt(0)
            val secondReleases = AtomicInt(0)
            val opened = CompletableDeferred<ByteSegments>()
            val reopened = CompletableDeferred<ByteSegments>()
            val staleDone = CompletableDeferred<Unit>()
            withContext(Dispatchers.Default) {
                // Thread X opens a value and hands it over, then uses the stale copy after the new owner has the slot.
                val x =
                    async {
                        val first = open(5, firstReleases)
                        opened.complete(first)
                        val second = reopened.await()
                        // The close came from another thread; this handle is stale now.
                        assertFailsWith<SegmentsGone> { first.size }
                        assertFailsWith<SegmentsGone> { first.forEachRun { } }
                        first.close() // a stale close must not end the value that reused the slot
                        staleDone.complete(Unit)
                        assertEquals(1, firstReleases.load())
                        second
                    }
                // Thread Y closes it, then opens values until one takes the slot that close freed (it is in Y's stripe cell
                // or on top of the free stack, so a few opens find it).
                val y =
                    async {
                        val first = opened.await()
                        val firstSlot = slotOf(first)
                        first.close()
                        val others = ArrayList<ByteSegments>()
                        var second: ByteSegments? = null
                        while (second == null && others.size < MAX_OPENS) {
                            val next = open(3, secondReleases)
                            if (slotOf(next) == firstSlot) second = next else others += next
                        }
                        assertNotNull(second, "no open took the slot the close freed")
                        reopened.complete(second)
                        staleDone.await()
                        assertEquals(0, secondReleases.load(), "the stale close ended the value that took the slot")
                        assertEquals(0 + 1 + 2, second.sum())
                        second.close()
                        others.forEach { it.close() }
                    }
                awaitAll(x, y)
            }
            assertEquals(1, firstReleases.load())
            assertEquals(baseline, openSegmentCount())
        }

    /** A buffer that runs [onFirstTouch] when the segments first re-point it: the instant a close from elsewhere would land. */
    private class TouchedBuffer(
        private val inner: PlatformBuffer,
        private val onFirstTouch: () -> Unit,
    ) : PlatformBuffer by inner {
        private var touched = false

        override fun setLimit(limit: Int) {
            if (!touched) {
                touched = true
                onFirstTouch()
            }
            inner.setLimit(limit)
        }
    }

    @Test
    fun aCloseThatLandsWhileARunIsBeingLentRefusesTheViewAndReleasesOnce() {
        val releases = AtomicInt(0)
        val inner = BufferFactory.managed().allocate(8.bytes)
        repeat(8) { inner.writeByte(it.toByte()) }
        inner.resetForRead()
        var segments: ByteSegments? = null
        val buffer = TouchedBuffer(inner) { segments!!.close() }
        val handle = SegmentTable.begin()
        val slot = SegmentTable.slotOf(handle)
        slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease { val _ = releases.fetchAndAdd(1) })), 0, 8)
        segments = byteSegmentsOf(handle)
        // The close lands between the check that the handle is open and the write that re-points the run.
        assertFailsWith<SegmentsGone> { segments.forEachRun { } }
        assertEquals(1, releases.load())
        assertFailsWith<SegmentsGone> { segments.forEachRun { } }
        segments.close()
        assertEquals(1, releases.load())
    }

    @Test
    fun aValueSharedAcrossThreadsGoesBackOnceAfterTheLastClose() =
        runTest {
            val baseline = openSegmentCount()
            val releases = AtomicInt(0)
            val shared = CompletableDeferred<ByteSegments>()
            val ownerClosed = CompletableDeferred<Unit>()
            withContext(Dispatchers.Default) {
                val owner =
                    async {
                        val a = open(6, releases)
                        shared.complete(a.share())
                        assertEquals(15, a.sum())
                        a.close()
                        // Asserted before the signal: after it the other thread may close the last handle (1 is then right).
                        assertEquals(0, releases.load())
                        ownerClosed.complete(Unit)
                    }
                val other =
                    async {
                        val b = shared.await()
                        ownerClosed.await()
                        // The owner has closed; the run is still held by this handle, and reads whole.
                        assertEquals(15, b.sum())
                        assertEquals(0, releases.load())
                        b.close()
                        assertEquals(1, releases.load())
                    }
                awaitAll(owner, other)
            }
            assertEquals(1, releases.load())
            assertEquals(baseline, openSegmentCount())
        }

    @Test
    fun twoThreadsRacingOneCloseReleaseItOnce() =
        runTest {
            val baseline = openSegmentCount()
            val releases = AtomicInt(0)
            repeat(ROUNDS) {
                val value = open(4, releases)
                val go = CompletableDeferred<Unit>()
                withContext(Dispatchers.Default) {
                    val closers =
                        List(2) {
                            async {
                                go.await()
                                value.close()
                            }
                        }
                    go.complete(Unit)
                    closers.awaitAll()
                }
            }
            assertEquals(ROUNDS, releases.load())
            assertEquals(baseline, openSegmentCount())
        }

    @Test
    fun valuesOpenedAndClosedOnDifferentThreadsAlwaysReadTheirOwnBytes() =
        runTest {
            val baseline = openSegmentCount()
            val releases = AtomicInt(0)
            val mismatches = AtomicInt(0)
            withContext(Dispatchers.Default) {
                val workers =
                    List(4) { worker ->
                        async {
                            repeat(ROUNDS) { round ->
                                val length = 2 + (worker + round) % 6
                                val value = open(length, releases)
                                if (value.sum() != length * (length - 1) / 2) {
                                    val _ = mismatches.fetchAndAdd(1)
                                }
                                value.close()
                                // A stale handle never reads, and its close never ends the value that took its slot.
                                assertFailsWith<SegmentsGone> { value.size }
                                value.close()
                            }
                        }
                    }
                workers.awaitAll()
            }
            assertEquals(0, mismatches.load())
            assertEquals(4 * ROUNDS, releases.load())
            assertEquals(baseline, openSegmentCount())
            assertNotEquals(0, ROUNDS)
        }

    private companion object {
        const val ROUNDS = 2_000
        const val MAX_OPENS = 6
    }
}
