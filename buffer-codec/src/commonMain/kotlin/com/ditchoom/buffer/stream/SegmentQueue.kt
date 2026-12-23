package com.ditchoom.buffer.stream

import com.ditchoom.buffer.BlockView
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.blockViewOf
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.releaseSegmentsRun
import com.ditchoom.buffer.pool.segmentsRunBytes
import com.ditchoom.buffer.pool.segmentsRunTotal
import com.ditchoom.buffer.pool.segmentsRunWindow

/**
 * The [com.ditchoom.buffer.pool.ByteSegments] a [DefaultStreamProcessor] holds, next to its chunk deque, and where the
 * stream reads from each. Made of arrays that grow and are reused, so appending and reading allocate nothing.
 *
 * The stream is a list of groups in arrival order: a chunk (in the processor's deque) or a segments handle (in the
 * ring here). [order] says which, but only while a handle is held; with none, every group is a chunk and [order] is
 * empty, which is the case the processor reads exactly as it did before segments existed.
 *
 * The head group's cursor is the run being read ([runIdx]) and how far into it ([runOff]). A run is read through one
 * re-pointed window; the run goes back to its pool as the cursor passes it.
 *
 * Single-threaded, like the processor.
 */
@OptIn(InternalBufferApi::class)
internal class SegmentQueue(
    private val chunks: ArrayDeque<ReadBuffer>,
) {
    // true = a segments handle, false = a chunk. Empty while no handle is held.
    private val order = ArrayDeque<Boolean>()
    private var handles = LongArray(INITIAL)
    private var first = 0

    /** Handles held, including the head one. */
    var count = 0
        private set

    private var runIdx = 0
    private var runOff = 0
    private var headRuns = 0
    private var headRunLen = 0

    /** Whether the stream's next byte is in a run of a held handle (not in a chunk). */
    fun headIsRun(): Boolean = count != 0 && order.first()

    /** [action] on every handle held, head first. */
    inline fun forEachHandle(action: (Long) -> Unit) {
        for (i in 0 until count) action(handleAt(i))
    }

    /** Whether the last group held is a chunk (or none is held): a chunk appended now stays last. */
    fun tailIsChunk(): Boolean = count == 0 || !order.last()

    /** Bytes left in the head run. */
    fun headRunRemaining(): Int = headRunLen - runOff

    /** The head run's first unread byte onward: valid until the next call that names the same memory. */
    fun headWindow(): ReadBuffer = segmentsRunWindow(handleToRead(0), runIdx, runOff)

    /** The windows that blocks are reading now, the innermost last. */
    private val lent = ArrayList<BlockView>(0)

    /** Whether the innermost of [lent] still reads with the memory's own cursor, which everything here moves. */
    private var lentSharesCursor = false

    /** The next [n] bytes of the head run for a block, with [headWindow]'s cursor until something else here moves it. */
    fun lendHead(n: Int): BlockView {
        val window = headWindow()
        window.setLimit(window.position() + n)
        val view = blockViewOf(window)
        lent.add(view)
        lentSharesCursor = true
        return view
    }

    /** The block that reads [view] is over. */
    fun lendingOver(view: BlockView) {
        view.finish()
        if (lent.isNotEmpty()) lent.removeAt(lent.size - 1) // empty when the block released the stream
        lentSharesCursor = false
    }

    /** Where the head run's first unread byte is in the run, for a slice that holds the run. */
    fun headHandle(): Long = handleToRead(0)

    fun headRunIndex(): Int = runIdx

    fun headRunOffset(): Int = runOff

    /** A chunk was appended: it goes after everything held. */
    fun chunkAppended() {
        if (count != 0) order.addLast(false)
    }

    /** [handle], which holds at least one run, goes after everything held. */
    fun append(handle: Long) {
        if (count == 0) repeat(chunks.size) { order.addLast(false) }
        if (count == handles.size) grow()
        handles[(first + count) and (handles.size - 1)] = handle
        count++
        order.addLast(true)
        if (order.size == 1) arm()
    }

    /** The head chunk was taken out of the deque. */
    fun chunkPopped() {
        if (count == 0) return
        order.removeFirst()
        arm()
    }

    /** [n] bytes of the head run were read; the run goes back when it is used up. */
    fun runConsumed(n: Int) {
        val handle = handleAt(0)
        val run = runIdx
        if (runPassed(n)) releaseSegmentsRun(handle, run)
    }

    /** Moves past [n] bytes of the head run, and past the run when that is all of it: true then, and the caller gives the run back. */
    fun runPassed(n: Int): Boolean {
        runOff += n
        if (runOff < headRunLen) return false
        val handle = handleAt(0)
        runIdx++
        runOff = 0
        if (runIdx < headRuns) {
            headRunLen = segmentsRunBytes(handle, runIdx)
            return true
        }
        first = (first + 1) and (handles.size - 1)
        count--
        if (count == 0) order.clear() else order.removeFirst()
        arm()
        return true
    }

    /** Gives back every handle still held (a run partly read included). */
    fun releaseAll() {
        for (i in lent.indices) lent[i].finish()
        lent.clear()
        lentSharesCursor = false
        while (count > 0) {
            byteSegmentsOf(handleAt(0)).close()
            first = (first + 1) and (handles.size - 1)
            count--
        }
        order.clear()
        runIdx = 0
        runOff = 0
    }

    // ---- reading across groups, from the head, without consuming

    private var wGroup = 0
    private var wChunk = 0
    private var wHandle = 0
    private var wRun = 0
    private var wHead = true

    /** Set by [walkTo]: where the byte is in the view it returned, counted from the view's position. */
    var walkIn = 0
        private set

    /** Starts a walk at the head group. Needs [count] > 0. */
    fun walkStart() {
        wGroup = 0
        wChunk = 0
        wHandle = 0
        wRun = if (order.first()) runIdx else 0
        wHead = true
    }

    /** The piece the walk is at: a chunk, or a run's unread bytes. */
    fun walkView(): ReadBuffer =
        if (order[wGroup]) {
            segmentsRunWindow(handleToRead(wHandle), wRun, if (wHead) runOff else 0)
        } else {
            chunks[wChunk]
        }

    fun walkIsRun(): Boolean = order[wGroup]

    fun walkNext() {
        wHead = false
        if (order[wGroup]) {
            wRun++
            if (wRun == segmentsRunTotal(handleAt(wHandle))) {
                wHandle++
                wGroup++
                wRun = 0
            }
        } else {
            wChunk++
            wGroup++
        }
    }

    /** The walk's run, for a slice that holds it: its handle, run index, and where its unread bytes start. */
    fun walkHandle(): Long = handleToRead(wHandle)

    fun walkRun(): Int = wRun

    fun walkRunStart(): Int = if (wHead) runOff else 0

    /** Walks to the piece holding the stream's byte [offset] (which must exist); [walkIn] is its place in the piece. */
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

    @PublishedApi internal fun handleAt(i: Int): Long = handles[(first + i) and (handles.size - 1)]

    /** [handleAt] for a caller about to read the run: a block that reads one has a cursor of its own from here on. */
    private fun handleToRead(i: Int): Long {
        if (lentSharesCursor) {
            lentSharesCursor = false
            lent.last().standAlone()
        }
        return handleAt(i)
    }

    /** The head group changed: when it is a handle, its cursor starts at its first run. */
    private fun arm() {
        if (order.isEmpty() || !order.first()) return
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
