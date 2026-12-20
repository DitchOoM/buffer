package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pointing a [ReadView] at a message and decoding it allocates nothing, for every base the library has. Fewest bytes over 8
 * rounds, as the other gates. Run under C1 too: `-PbufferTestJvmArgs=-XX:TieredStopAtLevel=1`.
 */
class ReadViewAllocationTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun fewestBytesOver8Rounds(block: () -> Unit): Long {
        val id = Thread.currentThread().id
        var best = Long.MAX_VALUE
        repeat(8) {
            val before = threads.getThreadAllocatedBytes(id)
            block()
            best = minOf(best, threads.getThreadAllocatedBytes(id) - before)
        }
        return best
    }

    @Test
    fun repointingAndReadingAllocateNothing() {
        for (factory in listOf(BufferFactory.Default, BufferFactory.managed())) {
            val base = factory.allocate((MESSAGES * SIZE).bytes)
            repeat(MESSAGES * SIZE / 8) { base.writeLong(it.toLong()) }
            base.resetForRead()
            val first = ReadView()
            val second = ReadView()
            val cycle = {
                var sum = 0L
                var from = 0
                while (from < MESSAGES * SIZE) {
                    first.over(base, from, SIZE) { a ->
                        second.over(base, from, SIZE) { b ->
                            sum += a.readInt() + a.readLong() + b.readLong() + b.readByte() + a.remaining()
                        }
                    }
                    from += SIZE
                }
                if (sum == -1L) error("keeps the loop")
            }
            repeat(300) { cycle() }
            assertEquals(0L, fewestBytesOver8Rounds(cycle), "$factory: re-pointing 2 views over $MESSAGES messages allocated")
        }
    }

    private companion object {
        const val MESSAGES = 1_000
        const val SIZE = 64
    }
}
