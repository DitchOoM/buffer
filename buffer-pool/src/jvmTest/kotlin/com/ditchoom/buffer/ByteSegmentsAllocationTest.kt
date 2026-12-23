package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.HELD_COMPACT_BELOW
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.forEachRunInPlace
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Sealing, reading and closing [com.ditchoom.buffer.pool.ByteSegments] allocate nothing once warm: a handle is one Long, the
 * slot and link records are reused, and the io pool's runs are views made once. What an app walks ([ByteSegments.forEachRun]) costs one
 * object per run, on purpose: the reader may keep it, and only an object that is never lent again can be refused for good. Gates take the fewest bytes over 8 rounds,
 * as the io pool's do: one round can be charged a JIT compile request's own allocation.
 */
@OptIn(InternalBufferApi::class)
class ByteSegmentsAllocationTest {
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

    /** Inline, so that [read] gets the segments as the Long they are and not in a box. */
    private inline fun sealAndRead(
        chain: ChainedWriteBuffer,
        longs: Int,
        calls: Int,
        crossinline read: (ByteSegments) -> Int = { inPlace(it) },
    ): () -> Unit =
        {
            var sum = 0
            for (call in 0 until calls) {
                for (i in 0 until longs) chain.writeLong(i.toLong())
                val segments = byteSegmentsOf(chain.sealHandle())
                sum += read(segments)
                sum += segments.size.toIntOrThrow()
                segments.close()
            }
            if (sum == -1) error("keeps the loop")
        }

    @Test
    fun sealingReadingAndClosingOneRunOnTheIoPoolAllocateNothing() {
        val chain = ChainedWriteBuffer() // BufferPool.io, every value kept in its run
        val cycle = sealAndRead(chain, longs = 8, calls = 2_000)
        repeat(200) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "2,000 seal/read/close cycles allocated")
    }

    private fun inPlace(segments: ByteSegments): Int {
        var sum = 0
        segments.forEachRunInPlace { sum += it.remaining() }
        return sum
    }

    private fun asAnApp(segments: ByteSegments): Int {
        var sum = 0
        segments.forEachRun {
            sum += it.remaining()
            kept = it
        }
        return sum
    }

    /** What a reader kept: with it the view leaves the walk, so no compiler takes its allocation away. */
    private var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER

    /** Exactly the lent view, neither a byte more nor less: more is a second object, less is a view that is lent twice. */
    @Test
    fun anAppsWalkAllocatesOneViewPerRunAndNothingElse() {
        val chain = ChainedWriteBuffer()
        val oneRun = sealAndRead(chain, longs = 8, calls = 2_000) { asAnApp(it) }
        repeat(200) { oneRun() }
        assertEquals(2_000 * VIEW_BYTES, fewestBytesOver8Rounds(oneRun), "2,000 values of one run")
        val threeRuns = sealAndRead(ChainedWriteBuffer(BufferPool.io), longs = 20_000, calls = 20) { asAnApp(it) }
        repeat(100) { threeRuns() }
        assertEquals(20 * 3 * VIEW_BYTES, fewestBytesOver8Rounds(threeRuns), "20 values of three runs")
    }

    /** While a second handle holds the memory each lend is a slice with a cursor of its own: one platform slice, and the view for an app. */
    @Test
    fun aRunThatTwoHandlesHoldCostsAPlatformSlice() {
        val memory = OneSlice(BufferFactory.managed().allocate(256.bytes))
        val first = byteSegmentsOfChunk(memory)
        val second = first.share()

        fun costs(
            bytes: Long,
            what: String,
            call: () -> Unit,
        ) {
            val round = { repeat(2_000) { call() } }
            repeat(200) { round() }
            assertEquals(bytes, fewestBytesOver8Rounds(round) / 2_000, "bytes $what, on top of the slice")
            memory.slices = 0
            call()
            assertEquals(1, memory.slices, "slices $what")
        }
        costs(0L, "in place") { first.forEachRunInPlace { kept = it } }
        costs(VIEW_BYTES, "for an app") { first.forEachRun { kept = it } }
        first.close()
        second.close()
    }

    /**
     * Counts the slices that are cut from it and hands out one that is there already: how many bytes a platform's slice takes is the
     * compiler's choice, and it may make another one at each place that cuts one.
     */
    private class OneSlice(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner {
        private val whole = inner.slice(0, inner.capacity, inner.byteOrder)
        var slices = 0

        override fun slice(byteOrder: ByteOrder): PlatformBuffer = error("a run is cut by its range")

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            slices++
            return whole
        }
    }

    @Test
    fun compactingASmallValueAllocatesNothingEither() {
        val chain = ChainedWriteBuffer(compactBelow = HELD_COMPACT_BELOW)
        val cycle = sealAndRead(chain, longs = 8, calls = 2_000) // 64 B a value
        repeat(200) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "2,000 compacting seal/read/close cycles allocated")
    }

    @Test
    fun aValueOfSeveralRunsAllocatesNothingEither() {
        val chain = ChainedWriteBuffer(BufferPool.io)
        // 20,000 longs = 160 KB: three 64 KiB runs
        val cycle = sealAndRead(chain, longs = 20_000, calls = 20)
        repeat(100) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "20 three-run seal/read/close cycles allocated")
    }

    @Test
    fun sharingAndClosingBothOwnersAllocateNothing() {
        val chain = ChainedWriteBuffer()
        val cycle = {
            var sum = 0
            for (call in 0 until 2_000) {
                repeat(8) { chain.writeLong(it.toLong()) }
                val first = byteSegmentsOf(chain.sealHandle())
                val second = first.share()
                first.close()
                sum += second.size.toIntOrThrow()
                second.close()
            }
            if (sum == -1) error("keeps the loop")
        }
        repeat(200) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "2,000 seal/share/close cycles allocated")
    }

    private companion object {
        /** A [com.ditchoom.buffer.pool.RunView]: a header of 12 B and four fields of 4 B, in units of 8 B. */
        const val VIEW_BYTES = 32L
    }
}
