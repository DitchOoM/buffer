@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.pool.releaseSegmentsRun
import com.ditchoom.buffer.pool.segmentsRunSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A release that throws keeps nothing else out: every other run goes back, once, and so does the handle's slot. */
class GiveBackThatThrowsTests {
    private class Refused(
        val run: Int,
    ) : RuntimeException("run $run")

    private val released = ArrayList<Int>()
    private val openBefore = openSegmentCount()

    /** Four runs of one byte, their number each; the releases of [throwing] throw once they are counted. */
    private fun runs(vararg throwing: Int): ByteSegments =
        foreignByteSegments(
            List(4) { run ->
                BufferFactory.managed().allocate(1.bytes).apply {
                    writeByte(run.toByte())
                    resetForRead()
                }
            },
        ) {
            val run = it[0].toInt()
            released += run
            if (run in throwing) throw Refused(run)
        }

    private fun assertAllBack() {
        assertEquals(listOf(0, 1, 2, 3), released)
        assertEquals(openBefore, openSegmentCount())
    }

    @Test
    fun aCloseReleasesTheOthersAndThrowsTheFirst() {
        val segments = runs(1, 2)
        val thrown = assertFailsWith<Refused> { segments.close() }
        assertEquals(1, thrown.run)
        assertEquals(listOf(2), thrown.suppressedExceptions.map { (it as Refused).run })
        assertAllBack()
        segments.close() // a second close does nothing
        assertAllBack()
    }

    @Test
    fun aReaderThatPassesTheRunsReleasesEachOnce() {
        val handle = handleOf(runs(0, 3))
        assertFailsWith<Refused> { releaseSegmentsRun(handle, 0) }
        releaseSegmentsRun(handle, 1)
        assertFailsWith<Refused> { releaseSegmentsRun(handle, 3) }
        assertAllBack()
    }

    @Test
    fun aRetainedSliceIsFreedAllTheSame() {
        val segments = runs(3)
        val slice = segmentsRunSlice(handleOf(segments), run = 3, from = 0, length = 1)
        segments.close()
        assertEquals(listOf(0, 1, 2), released)
        assertFailsWith<Refused> { slice.freeIfNeeded() }
        slice.freeIfNeeded()
        assertAllBack()
    }
}
