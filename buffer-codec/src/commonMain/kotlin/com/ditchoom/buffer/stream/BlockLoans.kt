@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.stream

import com.ditchoom.buffer.BlockView
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.blockViewOf
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.pool.releaseSegmentsRun

/**
 * The bytes of a [DefaultStreamProcessor] that blocks are reading now, and the one way its memory goes back.
 *
 * What a block was lent is its own until it ends, whatever it does to the stream meanwhile: reads on, inside another block too, or
 * releases it. So nothing goes back while any block reads: it waits, in the order it was given back, until the outermost block is over.
 * A call that passes several pieces holds them in the same way ([during]): the memory's owner may use the stream when it gets it back,
 * and finds it past everything that call read.
 *
 * A give-back that throws holds up none of the others: each one waiting is made, then the first throwable goes to the caller with the
 * later ones in it. When a block or a read threw already, that throwable stays the one the caller gets.
 *
 * Blocks end innermost first, since one is a call inside the other. Allocates a view per block; what waits is kept in arrays that are
 * used again.
 */
internal class BlockLoans {
    /** The blocks and the calls under way. */
    private var holding = 0

    /** The view that reads with the cursor of the run it is of, when one does: a field for each stream there is, not a list. */
    private var sharing: BlockView? = null

    /** What waits, in order: run [runs] of [handles], or the next of [chunks] where that is [A_CHUNK]. */
    private var handles = NO_HANDLES
    private var runs = NO_RUNS
    private val chunks = ArrayDeque<ReadBuffer>(0)
    private var waiting = 0
    private var given = 0

    /** [bytes] for a block, from their position to their limit. Nothing else reads with their cursor. */
    fun lend(bytes: ReadBuffer): BlockView {
        val view = blockViewOf(bytes)
        holding++
        return view
    }

    /** [lend] for a run's window, whose cursor is the block's until [cursorMoves]. */
    fun lendWindow(window: ReadBuffer): BlockView = lend(window).also { sharing = it }

    /** The cursor of a run is about to move: a block that reads with it has one of its own from here on. */
    fun cursorMoves() {
        sharing?.standAlone()
        sharing = null
    }

    /** Runs [block] on [view], which ends with it. */
    inline fun <T> reading(
        view: BlockView,
        crossinline block: ReadBuffer.() -> T,
    ): T {
        val result =
            try {
                view.block()
            } catch (e: Throwable) {
                end(view)
                letGoAfter(e)
                throw e
            }
        end(view)
        letGo()
        return result
    }

    private fun end(view: BlockView) {
        view.finish()
        if (sharing === view) sharing = null
    }

    /** Runs [read]: what it gives back goes when it is done. [undo] gets a result that the caller will not, because a give-back threw. */
    inline fun <T> during(
        undo: (T) -> Unit = {},
        crossinline read: () -> T,
    ): T {
        holding++
        val result =
            try {
                read()
            } catch (e: Throwable) {
                letGoAfter(e)
                throw e
            }
        try {
            letGo()
        } catch (e: Throwable) {
            try {
                undo(result)
            } catch (later: Throwable) {
                e.addSuppressed(later)
            }
            throw e
        }
        return result
    }

    /** The stream is past [chunk], or a block past a slice of one. A pooled one goes back once its slices are gone as well. */
    fun giveBack(chunk: ReadBuffer) {
        if (holding == 0) {
            chunk.freeIfNeeded()
        } else {
            chunks.addLast(chunk)
            putOff(0L, A_CHUNK)
        }
    }

    /** The stream is past run [run] of [handle] and every run before it; past the last one, the handle is closed. */
    fun giveBack(
        handle: Long,
        run: Int,
    ) {
        if (holding == 0) releaseSegmentsRun(handle, run) else putOff(handle, run)
    }

    private fun putOff(
        handle: Long,
        run: Int,
    ) {
        if (waiting == handles.size) {
            val size = maxOf(FIRST_SIZE, waiting * 2)
            handles = handles.copyOf(size)
            runs = runs.copyOf(size)
        }
        handles[waiting] = handle
        runs[waiting] = run
        waiting++
    }

    private fun letGo() {
        try {
            if (holding == 1 && waiting != 0) giveBackWaiting()
        } finally {
            holding--
        }
    }

    /** [letGo] for a call that ends with [thrown]. */
    private fun letGoAfter(thrown: Throwable) {
        try {
            letGo()
        } catch (e: Throwable) {
            thrown.addSuppressed(e)
        }
    }

    private fun giveBackWaiting() {
        var thrown: Throwable? = null
        while (given < waiting) {
            try {
                giveBackNext()
            } catch (e: Throwable) {
                if (thrown == null) thrown = e else thrown.addSuppressed(e)
            }
        }
        waiting = 0
        given = 0
        if (thrown != null) throw thrown
    }

    private fun giveBackNext() {
        val next = given++
        if (runs[next] == A_CHUNK) chunks.removeFirst().freeIfNeeded() else releaseSegmentsRun(handles[next], runs[next])
    }

    private companion object {
        const val FIRST_SIZE = 4

        /** No run: they count up from 0. */
        const val A_CHUNK = -1
        val NO_HANDLES = LongArray(0)
        val NO_RUNS = IntArray(0)
    }
}
