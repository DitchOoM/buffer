package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/** `set(index, source, sourceOffset, length)` allocates nothing on the JVM for heap and direct buffers on either side. */
class SetSourceRangeAllocationTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun minAllocatedBytes(copy: () -> Unit): Long {
        repeat(WARMUP) { copy() }
        val threadId = Thread.currentThread().id
        var min = Long.MAX_VALUE
        repeat(ROUNDS) {
            val before = threads.getThreadAllocatedBytes(threadId)
            repeat(COPIES) { copy() }
            min = minOf(min, threads.getThreadAllocatedBytes(threadId) - before)
        }
        return min
    }

    @Test
    fun allocatesNothingForAnyPairOfHeapAndDirect() {
        val factories = listOf("Default" to BufferFactory.Default, "managed" to BufferFactory.managed())
        for ((srcName, srcFactory) in factories) {
            for ((dstName, dstFactory) in factories) {
                val source = srcFactory.allocate(SIZE.bytes)
                val destination = dstFactory.allocate(SIZE.bytes)
                try {
                    for (i in 0 until SIZE) source.writeByte(i.toByte())
                    source.position(7)
                    val bytes = minAllocatedBytes { destination.set(3, source, 5, SIZE - 8) }
                    assertEquals(0L, bytes, "$srcName -> $dstName: bytes per $COPIES copies")
                } finally {
                    source.freeNativeMemory()
                    destination.freeNativeMemory()
                }
            }
        }
    }

    private companion object {
        const val SIZE = 1024
        const val WARMUP = 20_000
        const val ROUNDS = 8
        const val COPIES = 1_000
    }
}
