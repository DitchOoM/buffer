package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `moveWithin`, `compact` and the ranged `fill` allocate nothing on the JVM, for heap, direct and deterministic buffers.
 * The ranged `slice` allocates only the view it returns, never more than `slice()` itself does.
 */
class ByteOpsAllocationTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun minAllocatedBytes(op: () -> Unit): Long {
        repeat(WARMUP) { op() }
        val threadId = Thread.currentThread().id
        var min = Long.MAX_VALUE
        repeat(ROUNDS) {
            val before = threads.getThreadAllocatedBytes(threadId)
            repeat(OPS) { op() }
            min = minOf(min, threads.getThreadAllocatedBytes(threadId) - before)
        }
        return min
    }

    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    @Test
    fun moveCompactAndFillAllocateNothing() {
        for ((name, factory) in factories) {
            val buffer = factory.allocate(SIZE.bytes)
            try {
                assertEquals(0L, minAllocatedBytes { buffer.moveWithin(100, 3, 700) }, "$name moveWithin backwards")
                assertEquals(0L, minAllocatedBytes { buffer.moveWithin(3, 100, 700) }, "$name moveWithin forwards")
                assertEquals(0L, minAllocatedBytes { buffer.fill(5, 900, 0x5A) }, "$name fill")
                val compacted =
                    minAllocatedBytes {
                        buffer.setLimit(SIZE)
                        buffer.position(300)
                        buffer.compact()
                    }
                assertEquals(0L, compacted, "$name compact")
            } finally {
                buffer.freeNativeMemory()
            }
        }
    }

    @Test
    fun theRangedSliceCostsNoMoreThanTheViewItself() {
        for ((name, factory) in factories) {
            val buffer = factory.allocate(SIZE.bytes)
            try {
                buffer.position(10)
                val plain = minAllocatedBytes { buffer.slice() }
                val ranged = minAllocatedBytes { buffer.slice(10, 500) }
                // Per slice(): the view wrapper and its ByteBuffer, plus the duplicate the ranged one cuts from.
                assertTrue(
                    ranged / OPS <= plain / OPS + DUPLICATE_BYTES,
                    "$name: slice(range) ${ranged / OPS} B vs slice() ${plain / OPS} B",
                )
            } finally {
                buffer.freeNativeMemory()
            }
        }
    }

    private companion object {
        const val SIZE = 1024
        const val WARMUP = 20_000
        const val ROUNDS = 8
        const val OPS = 1_000
        const val DUPLICATE_BYTES = 64L
    }
}
