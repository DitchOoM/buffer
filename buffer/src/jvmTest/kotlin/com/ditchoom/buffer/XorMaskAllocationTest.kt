package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * `xorMaskCopy` and `xorMask` (WebSocket masking, once per frame) allocate nothing on the JVM for
 * heap and direct buffers in either byte order. Measured per thread with `getThreadAllocatedBytes`
 * as the fewest bytes over 8 rounds, so a JIT compile request charged to the thread does not count.
 * Must also hold under `-PbufferTestJvmArgs=-XX:TieredStopAtLevel=1`, where no escape analysis
 * removes a `ByteBuffer.duplicate()`.
 */
class XorMaskAllocationTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun fewestBytesOver8Rounds(op: () -> Unit): Long {
        repeat(WARMUP) { op() }
        val threadId = Thread.currentThread().id
        var min = Long.MAX_VALUE
        repeat(ROUNDS) {
            val before = threads.getThreadAllocatedBytes(threadId)
            repeat(OPS_PER_ROUND) { op() }
            min = minOf(min, threads.getThreadAllocatedBytes(threadId) - before)
        }
        return min
    }

    private fun forEachPair(block: (name: String, source: PlatformBuffer, destination: PlatformBuffer) -> Unit) {
        val factories = listOf("heap" to BufferFactory.managed(), "direct" to BufferFactory.Default)
        val orders = listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)
        for ((sourceName, sourceFactory) in factories) {
            for (sourceOrder in orders) {
                for ((destinationName, destinationFactory) in factories) {
                    for (destinationOrder in orders) {
                        val source = sourceFactory.allocate(FRAME.bytes, sourceOrder)
                        val destination = destinationFactory.allocate(FRAME.bytes, destinationOrder)
                        try {
                            for (i in 0 until FRAME) source.writeByte(i.toByte())
                            block("$sourceName/$sourceOrder -> $destinationName/$destinationOrder", source, destination)
                        } finally {
                            source.freeNativeMemory()
                            destination.freeNativeMemory()
                        }
                    }
                }
            }
        }
    }

    @Test
    fun xorMaskCopyAllocatesNothing() {
        forEachPair { name, source, destination ->
            val bytes =
                fewestBytesOver8Rounds {
                    source.position(0)
                    destination.resetForWrite()
                    destination.xorMaskCopy(source, MASK, 1)
                }
            assertEquals(0L, bytes, "$name: bytes allocated per $OPS_PER_ROUND xorMaskCopy calls")
        }
    }

    @Test
    fun xorMaskAllocatesNothing() {
        forEachPair { name, _, destination ->
            val bytes =
                fewestBytesOver8Rounds {
                    destination.position(0)
                    destination.xorMask(MASK, 3)
                }
            assertEquals(0L, bytes, "$name: bytes allocated per $OPS_PER_ROUND xorMask calls")
        }
    }

    private companion object {
        // A 125-byte payload (the largest single-byte-length WebSocket frame): 15 longs and a 5-byte tail.
        const val FRAME = 125
        const val MASK = 0x37FA213D
        const val WARMUP = 20_000
        const val ROUNDS = 8
        const val OPS_PER_ROUND = 1_000
    }
}
