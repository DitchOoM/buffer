package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ForeignRelease
import com.ditchoom.buffer.pool.RunKind
import com.ditchoom.buffer.pool.SegmentTable
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentsOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Strict mode of [ByteSegments]: a close from another thread that lands while a read is under way, with the order forced
 * (the reader holds a run, the closer closes, then the reader reads). The generation check misses it, and the read takes
 * bytes whose memory went back; strict mode refuses the close and gives nothing back. And a value opened in strict mode and
 * never closed is listed with the stack that opened it.
 */
@OptIn(InternalBufferApi::class, ExperimentalAtomicApi::class)
class StrictSegmentsTests {
    @AfterTest
    fun strictOff() {
        StrictBorrows.enabled = false
        StrictBorrows.takeFailures()
    }

    private fun open(
        length: Int,
        releases: AtomicInt,
    ): ByteSegments {
        val buffer = BufferFactory.managed().allocate(length.bytes)
        repeat(length) { buffer.writeByte((it + 1).toByte()) }
        buffer.resetForRead()
        val handle = SegmentTable.begin()
        val slot = SegmentTable.slotOf(handle)
        slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease { releases.fetchAndAdd(1) })), 0, length)
        return byteSegmentsOf(handle)
    }

    private class Race(
        val closeFailure: Throwable?,
        val releasesSeenByTheRead: Int,
        val sum: Int,
        val segments: ByteSegments,
    )

    /** The reader holds run 0 of a value, the closer closes it on another thread, then the reader reads the run. */
    private suspend fun readRacingAClose(releases: AtomicInt): Race {
        val segments = open(4, releases)
        val holding = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Throwable?>()
        return withContext(Dispatchers.Default) {
            val closer =
                async {
                    holding.await()
                    val failure = runCatching { segments.close() }.exceptionOrNull()
                    closed.complete(failure)
                    failure
                }
            var seen = -1
            var sum = 0
            segments.forEachRun { run ->
                holding.complete(Unit)
                closed.await()
                seen = releases.load()
                while (run.hasRemaining()) sum += run.readByte()
            }
            Race(closer.await(), seen, sum, segments)
        }
    }

    @Test
    fun withoutStrictModeACloseRacingAReadIsMissedAndTheReadTakesReleasedBytes() =
        runTest {
            val releases = AtomicInt(0)
            val race = readRacingAClose(releases)
            assertEquals(null, race.closeFailure)
            // The miss: the memory went back before the read, and the read neither threw nor knew.
            assertEquals(1, race.releasesSeenByTheRead)
            assertEquals(1 + 2 + 3 + 4, race.sum)
        }

    @Test
    fun strictModeRefusesACloseRacingAReadAndGivesNothingBack() =
        runTest {
            StrictBorrows.enabled = true
            val releases = AtomicInt(0)
            val race = readRacingAClose(releases)
            assertTrue(race.closeFailure is ReleasedWhileInUse, "the close that raced the read: ${race.closeFailure}")
            assertEquals(0, race.releasesSeenByTheRead, "the read's memory is still the value's")
            assertEquals(0, releases.load(), "a refused close gives nothing back")
            assertEquals(listOf(race.closeFailure), StrictBorrows.takeFailures())
            // A refused close keeps the value's slot out of the table for good, which a debugging mode may; the test gives it
            // back so the table is as it found it, and a count taken by a later test starts from zero.
            SegmentTable.reclaimRefused(handleOf(race.segments))
            assertEquals(1, releases.load())
        }

    @Test
    fun strictModeLetsACloseAfterTheReadThrough() {
        StrictBorrows.enabled = true
        val releases = AtomicInt(0)
        val segments = open(3, releases)
        var sum = 0
        segments.forEachRun { while (it.hasRemaining()) sum += it.readByte() }
        segments.close()
        assertEquals(6, sum)
        assertEquals(1, releases.load())
        assertEquals(emptyList(), StrictBorrows.takeFailures())
    }

    private fun openAndForget(releases: AtomicInt): ByteSegments = open(2, releases)

    @Test
    fun aValueOpenedInStrictModeAndNeverClosedIsListedWithWhereItWasOpened() {
        val epoch = StrictBorrows.epoch + 1
        StrictBorrows.epoch = epoch
        StrictBorrows.enabled = true
        val releases = AtomicInt(0)
        val closed = open(2, releases)
        closed.close()
        val forgotten = openAndForget(releases)
        val leaked = openSegmentsOf(epoch)
        assertEquals(1, leaked.size, "$leaked")
        assertTrue(leaked.single().stackTraceToString().contains("openAndForget"), leaked.single().stackTraceToString())
        forgotten.close()
        assertEquals(emptyList(), openSegmentsOf(epoch))
    }

    @Test
    fun withStrictModeOffNoSiteIsRecorded() {
        val releases = AtomicInt(0)
        val unrecorded = open(2, releases)
        assertEquals(null, SegmentTable.slotOf(handleOf(unrecorded)).opened)
        unrecorded.close()
    }
}
