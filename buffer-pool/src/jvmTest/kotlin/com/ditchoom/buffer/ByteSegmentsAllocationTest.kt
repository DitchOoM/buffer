package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.HELD_COMPACT_BELOW
import com.ditchoom.buffer.pool.byteSegmentsOf
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Sealing, reading and closing [com.ditchoom.buffer.pool.ByteSegments] allocate nothing once warm: a handle is one Long, the
 * slot and link records are reused, and the io pool's runs are views made once. Gates take the fewest bytes over 8 rounds,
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

    private fun sealAndRead(
        chain: ChainedWriteBuffer,
        longs: Int,
        calls: Int,
    ): () -> Unit =
        {
            var sum = 0
            for (call in 0 until calls) {
                for (i in 0 until longs) chain.writeLong(i.toLong())
                val segments = byteSegmentsOf(chain.sealHandle())
                segments.forEachRun { sum += it.remaining() }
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
}
