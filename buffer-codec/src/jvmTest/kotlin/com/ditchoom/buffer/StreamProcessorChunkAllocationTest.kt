package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.StreamTransform
import com.ditchoom.buffer.stream.append
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A plain chunk is the one-run segments of the single ingress, and wrapping it allocates nothing once warm: the
 * handle's slot and link are reused, and the chunk is read through the processor's own window. With a transform in
 * front (a stage that only looks), the append is still 0 B. Gates take the fewest bytes over 8 rounds: one round can be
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
                        sum += stream.readBufferScoped(length) { remaining() }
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
        // 48-byte pieces are copied into a tail block of the pool: the block's pooled handle is all that is allocated, one
        // per cycle (a frame inside the block is lent as a slice, so the frames are read with skip here).
        val run = cycle(stream, chunkBytes = 48, scoped = false)
        val perCycle = settledFewestBytes(run) / 50
        assertTrue(perCycle <= POOLED_HANDLE_BYTES, "48-byte pieces allocated $perCycle B a cycle: more than the tail block's handle")
    }

    @Test
    fun appendingWrappedChunksThroughATransformAllocatesNothing() {
        var seen = 0
        val stream =
            StreamProcessor.create(
                BufferPool(defaultBufferSize = 4096.bytes),
                transform = StreamTransform.observing { seen += it.remaining() },
            )
        val run = cycle(stream, chunkBytes = 4096, scoped = false)
        assertEquals(0L, settledFewestBytes(run), "50 appends through an observing transform allocated")
        assertEquals(true, seen > 0)
    }

    private companion object {
        const val POOLED_HANDLE_BYTES = 48L
        const val WARM_ROUNDS = 1000
        const val ATTEMPTS = 10
    }
}
