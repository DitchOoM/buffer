@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsAppendShared
import com.ditchoom.buffer.pool.segmentsBegin
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.pool.segmentsRunTotal
import com.ditchoom.buffer.pool.segmentsRunWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A run that is lent lies in memory larger than it. Cutting a slice of it, or sharing it, leaves the lent buffer's position and limit as they
 * were: a reader who goes on to its limit reads the run, never what lies behind it.
 */
class LentRunKeepsItsBoundsTests {
    /** One run of [SIZE] bytes, counting up, at the front of a link far larger. */
    private fun oneRun(): ByteSegments {
        val chain = ChainedWriteBuffer(BufferPool.io)
        repeat(SIZE) { chain.writeByte(it.toByte()) }
        return assertIs<ChainSeal.Fits>(chain.seal()).segments
    }

    /** Two runs in the same memory: a prefix of two bytes and 100 more, then 100 behind what is left of a reserved gap. */
    private fun twoRunsInOneLink(): ByteSegments {
        val chain = ChainedWriteBuffer(BufferPool.io)
        chain.gapCloseLimit = 50
        repeat(SIZE) { chain.writeByte(it.toByte()) }
        val slot = chain.reserve(8)
        repeat(SIZE) { chain.writeByte((SIZE + it).toByte()) }
        chain.settle(slot, 0) { }
        return assertIs<ChainSeal.Fits>(chain.seal()).segments.also { assertEquals(2, segmentsRunTotal(handleOf(it))) }
    }

    private fun assertRest(
        window: ReadBuffer,
        from: Int,
    ) {
        assertEquals(SIZE - from, window.remaining(), "what is left of the run")
        for (i in from until SIZE) assertEquals(i.toByte(), window.readByte())
        assertEquals(0, window.remaining())
    }

    private fun assertBytes(
        bytes: ReadBuffer,
        first: Int,
        length: Int,
    ) {
        assertEquals(length, bytes.remaining())
        repeat(length) { assertEquals((first + it).toByte(), bytes.readByte()) }
    }

    @Test
    fun aSliceOfTheRunLeavesTheWindowAsItWas() {
        val segments = oneRun()
        val handle = handleOf(segments)
        val window = segmentsRunWindow(handle, 0, 0)
        window.position(window.position() + 3)
        val limit = window.limit()
        val whole = segmentsRunSlice(handle, 0, 0, SIZE)
        assertEquals(limit, window.limit())
        val part = segmentsRunSlice(handle, 0, 10, 5)
        assertEquals(limit, window.limit())
        assertRest(window, from = 3)
        assertBytes(whole, 0, SIZE)
        assertBytes(part, 10, 5)
        whole.freeIfNeeded()
        part.freeIfNeeded()
        segments.close()
    }

    @Test
    fun aSliceThatWasGivenBackAgainLeavesTheWindowAsItWas() {
        val segments = oneRun()
        val window = segmentsRunWindow(handleOf(segments), 0, 0)
        segmentsRunSlice(handleOf(segments), 0, 0, SIZE).freeIfNeeded()
        assertRest(window, from = 0)
        segments.close()
    }

    @Test
    fun aSliceOfALaterRunInTheSameMemoryLeavesTheWindowAsItWas() {
        val segments = twoRunsInOneLink()
        val handle = handleOf(segments)
        val window = segmentsRunWindow(handle, 0, 0)
        val later = segmentsRunSlice(handle, 1, 0, SIZE)
        assertRest(window, from = 0)
        assertBytes(later, SIZE, SIZE)
        // The slice holds the memory too now: the later run is still lent whole.
        assertBytes(segmentsRunWindow(handle, 1, 0), SIZE, SIZE)
        val again = segmentsRunSlice(handle, 1, 1, SIZE - 1)
        assertBytes(again, SIZE + 1, SIZE - 1)
        later.freeIfNeeded()
        again.freeIfNeeded()
        segments.close()
    }

    @Test
    fun aShareInsideForEachRunLeavesTheLentRunAsItWas() {
        for (segments in listOf(oneRun(), twoRunsInOneLink())) {
            val copies = ArrayList<ByteSegments>()
            val runs = segmentsRunTotal(handleOf(segments))
            var seen = 0
            segments.forEachRun { run ->
                copies += segments.share()
                assertBytes(run, seen, SIZE)
                seen += SIZE
            }
            assertEquals(runs * SIZE, seen)
            segments.close()
            for (copy in copies) {
                var at = 0
                copy.forEachRun { run ->
                    assertBytes(run, at, SIZE)
                    at += SIZE
                }
                assertEquals(runs * SIZE, at)
                copy.close()
            }
        }
    }

    @Test
    fun anAppendSharedLeavesTheWindowAsItWas() {
        val segments = twoRunsInOneLink()
        val handle = handleOf(segments)
        val window = segmentsRunWindow(handle, 0, 0)
        val target = segmentsBegin()
        segmentsAppendShared(target, handle, 0, 4, 10)
        segmentsAppendShared(target, handle, 1, 0, SIZE)
        assertRest(window, from = 0)
        segments.close()
        assertBytes(segmentsRunWindow(target, 0, 0), 4, 10)
        assertBytes(segmentsRunWindow(target, 1, 0), SIZE, SIZE)
        byteSegmentsOf(target).close()
    }

    private companion object {
        const val SIZE = 100
    }
}
