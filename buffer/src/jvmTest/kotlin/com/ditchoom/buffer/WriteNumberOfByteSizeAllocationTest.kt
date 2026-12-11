package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `writeNumberOfByteSize` allocates nothing in steady state in either byte order. Run under C1
 * (`-PbufferTestJvmArgs=-XX:TieredStopAtLevel=1`) a progression held in a local val shows up as 24 B a call,
 * because only C2's escape analysis removes it.
 */
class WriteNumberOfByteSizeAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun allocatedBytes(): Long = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)

    private fun fewestBytesOver8Rounds(block: () -> Unit): Long {
        repeat(2_000) { block() }
        var best = Long.MAX_VALUE
        repeat(8) {
            val before = allocatedBytes()
            block()
            best = minOf(best, allocatedBytes() - before)
        }
        return best
    }

    private fun bytesPerCall(order: ByteOrder): Long {
        val buffer = BufferFactory.Default.allocate(64.bytes, order)
        return fewestBytesOver8Rounds {
            buffer.resetForWrite()
            for (size in 1..8) buffer.writeNumberOfByteSize(0x0102030405060708L, size)
        }
    }

    @Test
    fun bigEndianAllocatesNothing() = assertEquals(0L, bytesPerCall(ByteOrder.BIG_ENDIAN))

    @Test
    fun littleEndianAllocatesNothing() = assertEquals(0L, bytesPerCall(ByteOrder.LITTLE_ENDIAN))
}
