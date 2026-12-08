package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.writeString
import com.ditchoom.buffer.writeText
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/** Text into a [GrowableWriteBuffer] with room allocates nothing: it is encoded in place, with no staging copy. */
class GrowableTextAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    /** Fewest bytes per call over 8 rounds: one round can be charged a JIT compile request's own allocation. */
    private fun bytesPerCall(block: () -> Unit): Long {
        val calls = 2_000
        repeat(20_000) { block() }
        return (1..8).minOf {
            val before = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            for (i in 0 until calls) block()
            (threadBean.getThreadAllocatedBytes(Thread.currentThread().id) - before) / calls
        }
    }

    @Test
    fun textAllocatesNothing() {
        for (factory in listOf(BufferFactory.Default, BufferFactory.managed())) {
            // 1,024 ASCII chars into 2,048 bytes take the measuring path (3,072 at worst), the rest do not.
            for ((capacity, text) in listOf(256 to "topic/a", 2048 to "x".repeat(1024), 4096 to "é世ü界".repeat(256))) {
                val g = GrowableWriteBuffer().apply { attach(factory, capacity) }
                val written =
                    bytesPerCall {
                        g.position(0)
                        g.writeText(text)
                    }
                val string =
                    bytesPerCall {
                        g.position(0)
                        g.writeString(text)
                    }
                assertEquals(0L to 0L, written to string, "$capacity bytes, ${text.length} chars (writeText to writeString)")
                g.freeAndDetach()
            }
        }
    }
}
