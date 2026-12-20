package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `write(source, sourceOffset, length)` allocates nothing on the JVM for heap and direct buffers
 * on either side. Measured per thread with `getThreadAllocatedBytes`, as the minimum over several
 * rounds so a one-off JIT compile request charged to the thread does not count.
 */
class WriteSourceRangeAllocationTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun minAllocatedBytes(copy: () -> Unit): Long {
        repeat(WARMUP) { copy() }
        val threadId = Thread.currentThread().id
        var min = Long.MAX_VALUE
        repeat(ROUNDS) {
            val before = threads.getThreadAllocatedBytes(threadId)
            repeat(COPIES_PER_ROUND) { copy() }
            min = minOf(min, threads.getThreadAllocatedBytes(threadId) - before)
        }
        return min
    }

    private fun assertAllocationFree(
        name: String,
        sourceFactory: BufferFactory,
        destinationFactory: BufferFactory,
        sourceOrder: ByteOrder,
    ) {
        val source = sourceFactory.allocate(SIZE.bytes, sourceOrder)
        val destination = destinationFactory.allocate(SIZE.bytes)
        try {
            for (i in 0 until SIZE) source.writeByte(i.toByte())
            source.position(7)
            val bytes =
                minAllocatedBytes {
                    destination.resetForWrite()
                    destination.write(source, 3, SIZE - 5)
                }
            assertEquals(0L, bytes, "$name: bytes allocated per $COPIES_PER_ROUND copies")
            assertEquals(7, source.position(), "$name: source position unchanged")
        } finally {
            source.freeNativeMemory()
            destination.freeNativeMemory()
        }
    }

    @Test
    fun copiesAllocateNothingForHeapAndDirectBuffersOnEitherSide() {
        val heap = BufferFactory.managed()
        val direct = BufferFactory.Default
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            assertAllocationFree("heap -> heap ($order)", heap, heap, order)
            assertAllocationFree("direct -> direct ($order)", direct, direct, order)
            assertAllocationFree("heap -> direct ($order)", heap, direct, order)
            assertAllocationFree("direct -> heap ($order)", direct, heap, order)
        }
    }

    private companion object {
        const val SIZE = 4096
        const val WARMUP = 20_000
        const val ROUNDS = 8
        const val COPIES_PER_ROUND = 1_000
    }
}
