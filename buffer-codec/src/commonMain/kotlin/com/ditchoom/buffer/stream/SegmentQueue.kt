package com.ditchoom.buffer.stream

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.releaseSegmentsRun
import com.ditchoom.buffer.pool.segmentsRunBytes
import com.ditchoom.buffer.pool.segmentsRunTotal
import com.ditchoom.buffer.pool.segmentsRunWindow

/**
 * The [com.ditchoom.buffer.pool.ByteSegments] a [DefaultStreamProcessor] holds, and where the stream reads from each.
 * Made of arrays that grow and are reused, so appending and reading allocate nothing. A plain chunk is a handle of one
 * run, so every appended byte is held the same way.
 *
 * The stream is a ring of handles in arrival order. The head handle's cursor is the run being read ([runIdx]) and how
 * far into it ([runOff]). A run is read through one re-pointed window; the run goes back to its pool as the cursor
 * passes it.
 *
 * Single-threaded, like the processor.
 */
@OptIn(InternalBufferApi::class)
internal class SegmentQueue {
    private var handles = LongArray(INITIAL)
    private var first = 0

    /** Handles held, including the head one. */
    var count = 0
        private set

    private var runIdx = 0
    private var runOff = 0
    private var headRuns = 0
    private var headRunLen = 0

    /** Bytes left in the head run. */
    fun headRunRemaining(): Int = headRunLen - runOff

    /** The head run's first unread byte onward: valid until the next call that names the same memory. */
    fun headWindow(): ReadBuffer = segmentsRunWindow(handleAt(0), runIdx, runOff)

    /** Where the head run's first unread byte is in the run, for a slice that holds the run. */
    fun headHandle(): Long = handleAt(0)

    fun headRunIndex(): Int = runIdx

    fun headRunOffset(): Int = runOff

    /** [handle], which holds at least one run, goes after everything held. */
    fun append(handle: Long) {
        if (count == handles.size) grow()
        handles[(first + count) and (handles.size - 1)] = handle
        count++
        if (count == 1) arm()
    }

    /** [n] bytes of the head run were read; the run goes back when it is used up. */
    fun runConsumed(n: Int) {
        runOff += n
        if (runOff < headRunLen) return
        val handle = handleAt(0)
        releaseSegmentsRun(handle, runIdx)
        runIdx++
        runOff = 0
        if (runIdx < headRuns) {
            headRunLen = segmentsRunBytes(handle, runIdx)
            return
        }
        first = (first + 1) and (handles.size - 1)
        count--
        if (count != 0) arm()
    }

    /** Gives back every handle still held (a run partly read included). */
    fun releaseAll() {
        while (count > 0) {
            byteSegmentsOf(handleAt(0)).close()
            first = (first + 1) and (handles.size - 1)
            count--
        }
        runIdx = 0
        runOff = 0
    }

    // ---- reading across groups, from the head, without consuming

    private var wHandle = 0
    private var wRun = 0
    private var wHead = true

    /** Set by [walkTo]: where the byte is in the view it returned, counted from the view's position. */
    var walkIn = 0
        private set

    /** Starts a walk at the head handle's cursor. Needs [count] > 0. */
    fun walkStart() {
        wHandle = 0
        wRun = runIdx
        wHead = true
    }

    /** The run the walk is at: its unread bytes. */
    fun walkView(): ReadBuffer = segmentsRunWindow(handleAt(wHandle), wRun, if (wHead) runOff else 0)

    fun walkNext() {
        wHead = false
        wRun++
        if (wRun == segmentsRunTotal(handleAt(wHandle))) {
            wHandle++
            wRun = 0
        }
    }

    /** The walk's run, for a slice that holds it: its handle, run index, and where its unread bytes start. */
    fun walkHandle(): Long = handleAt(wHandle)

    fun walkRun(): Int = wRun

    fun walkRunStart(): Int = if (wHead) runOff else 0

    /** Walks to the run holding the stream's byte [offset] (which must exist); [walkIn] is its place in the piece. */
    fun walkTo(offset: Int): ReadBuffer {
        walkStart()
        var left = offset
        while (true) {
            val view = walkView()
            val size = view.remaining()
            if (left < size) {
                walkIn = left
                return view
            }
            left -= size
            walkNext()
        }
    }

    private fun handleAt(i: Int): Long = handles[(first + i) and (handles.size - 1)]

    /** The head handle changed: its cursor starts at its first run. */
    private fun arm() {
        val handle = handleAt(0)
        runIdx = 0
        runOff = 0
        headRuns = segmentsRunTotal(handle)
        headRunLen = segmentsRunBytes(handle, 0)
    }

    private fun grow() {
        val grown = LongArray(handles.size * 2)
        for (i in 0 until count) grown[i] = handleAt(i)
        handles = grown
        first = 0
    }

    private companion object {
        const val INITIAL = 4
    }
}
