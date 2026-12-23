@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.stream

import com.ditchoom.buffer.BlockView
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.blockViewOf
import com.ditchoom.buffer.pool.releaseSegmentsRun

/**
 * The bytes of a [DefaultStreamProcessor] that blocks are reading now, and the one way its memory goes back.
 *
 * What a block was lent is its own until it ends, whatever it does to the stream meanwhile: reads on, inside another block too, or
 * releases it. So nothing goes back while any block reads: it waits, in the order it was given back, until the outermost block is over.
 *
 * Blocks end innermost first, since one is a call inside the other. Allocates a view per block; what waits is kept in arrays that are
 * used again.
 */
internal class BlockLoans {
    private var reading = 0

    /** The view that reads with the cursor of the run it is of, when one does: a field for each stream there is, not a list. */
    private var sharing: BlockView? = null

    private val chunks = ArrayDeque<ReadBuffer>(0)
    private var handles = NO_HANDLES
    private var runs = NO_RUNS
    private var waiting = 0
    private var given = 0

    /** [bytes] for a block, from their position to their limit. Nothing else reads with their cursor. */
    fun lend(bytes: ReadBuffer): BlockView {
        val view = blockViewOf(bytes)
        reading++
        return view
    }

    /** [lend] for a run's window, whose cursor is the block's until [cursorMoves]. */
    fun lendWindow(window: ReadBuffer): BlockView = lend(window).also { sharing = it }

    /** The cursor of a run is about to move: a block that reads with it has one of its own from here on. */
    fun cursorMoves() {
        sharing?.standAlone()
        sharing = null
    }

    /** The block that reads [view] is over. */
    fun over(view: BlockView) {
        view.finish()
        if (sharing === view) sharing = null
        reading--
        if (reading == 0) giveBackWaiting()
    }

    /** The stream is past [chunk]. A pooled one goes back once its slices are gone as well. */
    fun giveBack(chunk: ReadBuffer) {
        if (reading == 0) free(chunk) else chunks.addLast(chunk)
    }

    /** The stream is past run [run] of [handle] and every run before it; past the last one, the handle is closed. */
    fun giveBack(
        handle: Long,
        run: Int,
    ) {
        if (reading == 0) {
            releaseSegmentsRun(handle, run)
            return
        }
        if (waiting == handles.size) {
            val size = maxOf(FIRST_SIZE, waiting * 2)
            handles = handles.copyOf(size)
            runs = runs.copyOf(size)
        }
        handles[waiting] = handle
        runs[waiting] = run
        waiting++
    }

    private fun giveBackWaiting() {
        while (given < waiting) {
            val next = given++
            releaseSegmentsRun(handles[next], runs[next])
        }
        waiting = 0
        given = 0
        while (chunks.isNotEmpty()) free(chunks.removeFirst())
    }

    private fun free(chunk: ReadBuffer) {
        (chunk as? PlatformBuffer)?.freeNativeMemory()
    }

    private companion object {
        const val FIRST_SIZE = 4
        val NO_HANDLES = LongArray(0)
        val NO_RUNS = IntArray(0)
    }
}
