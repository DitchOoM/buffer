package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.StreamTransform
import com.ditchoom.buffer.stream.append
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A plain chunk is the one-run segments of the single ingress, and wrapping it allocates nothing once warm: the
 * handle's slot and link are reused, and the chunk is read through the processor's own window. With a transform in
 * front (a stage that only looks), the append costs the view its block is lent. Gates take the fewest bytes over 8 rounds: one round can be
 * charged a JIT compile request's own allocation.
 */
class StreamProcessorChunkAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun allocatedBytes(): Long = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)

    private fun fewestBytesOver8Rounds(block: () -> Unit): Long {
        var best = Long.MAX_VALUE
        repeat(8) {
            val before = allocatedBytes()
            block()
            best = minOf(best, allocatedBytes() - before)
        }
        return best
    }

    /** What a block was lent last, so that no compiler takes the view's allocation away. */
    private var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
    private val keeping: ReadBuffer.() -> Int = { remaining().also { kept = this } }

    /**
     * Warms [run] until the JIT has settled, then takes the fewest bytes over 8 rounds. A compile that lands late (the
     * machine is busy) can leave a round allocating what the compiled code does not, so the gate warms and measures up
     * to [ATTEMPTS] times and asserts on the last measurement: an allocation that is really there is in every attempt.
     *
     * It returns 0 at the first attempt whose minimum is 0, so a fork that allocates in most rounds still passes. The
     * `jvmTestNoEscapeAnalysis` lane (a dependency of `check`) closes that: with escape analysis off an allocation that
     * is in the code is in every round of every fork.
     */
    private fun settledFewestBytes(run: () -> Unit): Long {
        var best = Long.MAX_VALUE
        repeat(ATTEMPTS) {
            repeat(WARM_ROUNDS) { run() }
            best = fewestBytesOver8Rounds(run)
            if (best == 0L) return 0L
        }
        return best
    }

    private fun cycle(
        stream: StreamProcessor,
        chunkBytes: Int,
        scoped: Boolean,
    ): () -> Unit {
        val frames = 16
        val body = 100
        val all = ByteArray(frames * (4 + body))
        var at = 0
        repeat(frames) {
            all[at + 3] = body.toByte()
            at += 4 + body
        }
        val chunks =
            all.toList().chunked(chunkBytes).map { part ->
                val buffer = BufferFactory.Default.allocate(part.size.bytes)
                for (b in part) buffer.writeByte(b)
                buffer.resetForRead()
                buffer
            }
        val limits = IntArray(chunks.size) { chunks[it].limit() }
        return {
            var sum = 0
            repeat(50) {
                for (i in chunks.indices) {
                    chunks[i].position(0)
                    chunks[i].setLimit(limits[i])
                    stream.append(chunks[i])
                }
                while (stream.available() >= Int.SIZE_BYTES) {
                    val length = stream.peekInt()
                    if (stream.available() < Int.SIZE_BYTES + length) break
                    stream.skip(Int.SIZE_BYTES)
                    if (scoped) {
                        sum += stream.readBufferScoped(length, keeping)
                    } else {
                        sum += length
                        stream.skip(length)
                    }
                }
            }
            if (sum == -1) error("keeps the loop")
        }
    }

    @Test
    fun appendingWrappedChunksAllocatesNothing() {
        val stream = StreamProcessor.create(BufferPool(defaultBufferSize = 4096.bytes))
        // skip, not readBufferScoped: a frame inside a partly read chunk is lent as a slice of it (as before this change)
        val run = cycle(stream, chunkBytes = 4096, scoped = false)
        assertEquals(0L, settledFewestBytes(run), "50 appends of one 4096-byte wrapped chunk allocated")
    }

    @Test
    fun appendingWrappedChunksThatFramesStraddleAllocatesNothing() {
        val stream = StreamProcessor.create(BufferPool(defaultBufferSize = 4096.bytes))
        val run = cycle(stream, chunkBytes = 48, scoped = false)
        assertEquals(0L, settledFewestBytes(run), "50 appends of 48-byte wrapped chunks allocated")
    }

    /** A scoped read lends an app's block one view, exactly: the copy of a frame that straddles chunks is made in the stream's scratch. */
    @Test
    fun readingFramesThatStraddleWrappedChunksAllocatesTheViewEachBlockIsLent() {
        val stream = StreamProcessor.create(BufferPool(defaultBufferSize = 4096.bytes))
        val run = cycle(stream, chunkBytes = 48, scoped = true)
        repeat(ATTEMPTS * WARM_ROUNDS) { run() }
        assertEquals(50 * 16 * VIEW_BYTES, fewestBytesOver8Rounds(run), "50 times 16 frames read from 48-byte wrapped chunks allocated")
    }

    /** The transform's block is an app's: each append lends it one view of its own, exactly, which it may keep and which then is refused. */
    @Test
    fun appendingWrappedChunksThroughATransformAllocatesTheViewItsBlockIsLent() {
        var seen = 0
        var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER // so no compiler takes the view's allocation away
        val stream =
            StreamProcessor.create(
                BufferPool(defaultBufferSize = 4096.bytes),
                transform =
                    StreamTransform.observing {
                        seen += it.remaining()
                        kept = it
                    },
            )
        val run = cycle(stream, chunkBytes = 4096, scoped = false)
        repeat(ATTEMPTS * WARM_ROUNDS) { run() }
        assertEquals(50 * VIEW_BYTES, fewestBytesOver8Rounds(run), "50 appends through an observing transform allocated")
        assertEquals(true, seen > 0 && kept !== ReadBuffer.EMPTY_BUFFER)
    }

    private companion object {
        const val WARM_ROUNDS = 1000
        const val ATTEMPTS = 10

        /** The view of a run that is lent to an app: a header of 12 B and four fields of 4 B, in units of 8 B. */
        const val VIEW_BYTES = 32L
    }
}
