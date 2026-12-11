package com.ditchoom.buffer.codec

import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.bytes
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Building, composing and reading a [WireSize] or [com.ditchoom.buffer.ByteCount] allocates nothing. */
class WireSizeAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private var sink = 0L

    /** Fewest bytes per call over 8 rounds: one round can be charged a JIT compile request's own allocation. */
    private inline fun bytesPerCall(block: (Int) -> Long): Long {
        val calls = 2_000
        repeat(20_000) { sink += block(it) }
        return (1..8).minOf {
            val before = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            for (i in 0 until calls) sink += block(i)
            (threadBean.getThreadAllocatedBytes(Thread.currentThread().id) - before) / calls
        }
    }

    @Test
    fun wireSizeOperationsAllocateNothing() {
        val a = WireSize.between(10.bytes, 200.bytes, 40.bytes)
        val b = WireSize.atLeast(4.bytes, 9.bytes)
        val c = WireSize.exact(8.bytes)
        val results =
            mapOf(
                "construct" to bytesPerCall { WireSize.between(it.bytes, (it + 100).bytes, (it + 50).bytes).min.inWholeBytes },
                "plus" to bytesPerCall { (a + c + b).likely.inWholeBytes },
                "or" to bytesPerCall { (a or c).likely.inWholeBytes },
                "times" to bytesPerCall { (a * 3).min.inWholeBytes + a.repeated(1, 4).likely.inWholeBytes },
                "utf8" to bytesPerCall { WireSize.utf8(it).likely.inWholeBytes },
                "fold" to
                    bytesPerCall {
                        a.fold(
                            exact = { s -> s.inWholeBytes },
                            atLeast = { m, l -> m.inWholeBytes + l.inWholeBytes },
                            atMost = { m, l -> m.inWholeBytes + l.inWholeBytes },
                            between = { m, x, l -> m.inWholeBytes + x.inWholeBytes + l.inWholeBytes },
                        )
                    },
            )
        assertEquals(results.keys.associateWith { 0L }, results)
    }

    @Test
    fun theMeterSeesAllocation() {
        // Control: rendering a size builds a String, so the meter must report bytes here.
        assertTrue(
            bytesPerCall {
                WireSize
                    .exact(it.bytes)
                    .toString()
                    .length
                    .toLong()
            } > 0,
        )
    }

    @Test
    fun byteCountOperationsAllocateNothing() {
        val results =
            mapOf(
                "units" to bytesPerCall { (it.KiB + it.bytes).inWholeBytes },
                "arithmetic" to bytesPerCall { ((it.bytes + 5.KiB) * 3 / 2).inWholeBytes },
                "compare" to bytesPerCall { if (it.bytes < 5.KiB) 1L else 2L },
                "toInt" to bytesPerCall { it.bytes.toIntOrThrow().toLong() },
            )
        assertEquals(results.keys.associateWith { 0L }, results)
    }
}
