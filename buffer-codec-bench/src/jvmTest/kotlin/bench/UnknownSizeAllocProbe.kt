package bench

import bench.encode.CountingFactory
import bench.encode.TextEncoder
import bench.encode.asciiText
import bench.encode.encodeGrowingAndRetrying
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/** Allocation per unknown-size encode, old against new: the fewest bytes per call over 8 rounds (printed). */
class UnknownSizeAllocProbe {
    private val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun bytesPerCall(
        calls: Int,
        block: () -> Unit,
    ): Long {
        repeat(calls * 2) { block() }
        val thread = Thread.currentThread().id
        return (1..8).minOf {
            val before = mx.getThreadAllocatedBytes(thread)
            repeat(calls) { block() }
            (mx.getThreadAllocatedBytes(thread) - before) / calls
        }
    }

    @Test
    fun oldAgainstNew() {
        for (size in listOf(64, 8 * 1024, 65 * 1024, 1 shl 20)) {
            val encoder = TextEncoder(asciiText(size))
            val calls = if (size >= 1 shl 20) 60 else 2_000
            val old = bytesPerCall(calls) { encoder.encodeGrowingAndRetrying().freeNativeMemory() }
            val new = bytesPerCall(calls) { encoder.encodeToPlatformBuffer(Unit).freeNativeMemory() }
            val check = encoder.encodeToPlatformBuffer(Unit)
            assertEquals(size, check.limit())
            check.freeNativeMemory()
            val oldFactory = CountingFactory()
            val oldEncodes = TextEncoder(asciiText(size)).also { it.encodeGrowingAndRetrying(oldFactory).freeNativeMemory() }.encodes
            val newFactory = CountingFactory()
            val newEncoder = TextEncoder(asciiText(size))
            newEncoder.encodeToPlatformBuffer(Unit, newFactory).freeNativeMemory()
            println(
                "UNKNOWN-ENCODE-ALLOC $size B: heap old=$old new=$new B/op; " +
                    "native old=${oldFactory.allocatedBytes} new=${newFactory.allocatedBytes} B/op; " +
                    "encodes old=$oldEncodes new=${newEncoder.encodes}",
            )
        }
    }
}
