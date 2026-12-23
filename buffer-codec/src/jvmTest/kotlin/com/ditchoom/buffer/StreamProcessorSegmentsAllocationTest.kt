package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.stream.StreamProcessor
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Appending [ByteSegments] and parsing across their runs allocate nothing once warm: the processor keeps the handle and
 * a run cursor, reads each run through one re-pointed window, and the runs go back to a pool as they are passed.
 * Gates take the fewest bytes over 8 rounds: one round can be charged a JIT compile request's own allocation.
 */
@OptIn(InternalBufferApi::class)
class StreamProcessorSegmentsAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    /** What a block was lent last, so that no compiler takes the view's allocation away. */
    private var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
    private val keeping: ReadBuffer.() -> Int = { remaining().also { kept = this } }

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

    /** [frames] frames of a 4-byte length and [body] body bytes, sealed into runs of [runBytes] bytes each. */
    private fun sealFrames(
        chain: ChainedWriteBuffer,
        frames: Int,
        body: Int,
    ): ByteSegments {
        for (f in 0 until frames) {
            chain.writeInt(body)
            for (i in 0 until body) chain.writeByte(i.toByte())
        }
        return byteSegmentsOf(chain.sealHandle())
    }

    private fun parseCycle(
        runBytes: Int,
        frames: Int,
        body: Int,
        scoped: Boolean,
    ): () -> Unit {
        val pool = BufferPool(defaultBufferSize = 4096.bytes)
        val runs = BufferPool(maxPoolSize = 64, defaultBufferSize = runBytes.bytes)
        val chain = ChainedWriteBuffer(runs)
        val stream = StreamProcessor.create(pool)
        return {
            var sum = 0
            repeat(50) {
                stream.append(sealFrames(chain, frames, body))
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

    /** A scoped read lends an app's block one view, exactly, and nothing else: no slice, no handle, no copy but the pool's own. */
    @Test
    fun parsingFramesInsideOneRunAllocatesTheViewEachBlockIsLent() {
        val cycle = parseCycle(runBytes = 4096, frames = 16, body = 100, scoped = true)
        repeat(300) { cycle() }
        assertEquals(50 * 16 * VIEW_BYTES, fewestBytesOver8Rounds(cycle), "50 appends of 16 frames in one run allocated")
    }

    @Test
    fun parsingFramesThatStraddleRunsAllocatesTheViewEachBlockIsLent() {
        // 16-byte runs against 104-byte frames: every frame, header included, straddles runs; the straddling bodies are
        // copied once into a pool buffer, which is a pool hit once warm.
        val cycle = parseCycle(runBytes = 16, frames = 4, body = 100, scoped = true)
        repeat(300) { cycle() }
        assertEquals(50 * 4 * VIEW_BYTES, fewestBytesOver8Rounds(cycle), "50 appends of 4 straddling frames allocated")
    }

    @Test
    fun peekingAndSkippingInsideOneRunAllocatesNothing() {
        val cycle = parseCycle(runBytes = 4096, frames = 16, body = 100, scoped = false)
        repeat(300) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "50 appends of 16 frames, skipped in one run, allocated")
    }

    @Test
    fun peekingAndSkippingAcrossRunsAllocatesNothing() {
        val cycle = parseCycle(runBytes = 16, frames = 4, body = 100, scoped = false)
        repeat(300) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "50 appends of 4 frames, skipped across runs, allocated")
    }

    private companion object {
        /** A header of 12 B and four fields of 4 B, in units of 8 B. */
        const val VIEW_BYTES = 32L
    }
}
