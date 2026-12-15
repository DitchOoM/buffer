package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A loop callback's 64-byte frame read through the checked view allocates nothing: lend, a view codec's decode (a length, a
 * sequence number, the rest skipped), a bulk copy of a frame into a direct buffer (which reaches the lent buffer's own
 * `ByteBuffer.put` through the view, never `readByteArray`), and the end. Fewest bytes over 8 rounds, as the other gates.
 * Run under C1 too: `-PbufferTestJvmArgs=-XX:TieredStopAtLevel=1`, and without escape analysis (`-XX:-DoEscapeAnalysis`).
 */
@OptIn(InternalBufferApi::class)
class LoopViewAllocationTest {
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

    private fun frames(
        factory: BufferFactory,
        count: Int,
    ): PlatformBuffer {
        val buffer = factory.allocate((count * FRAME).bytes)
        repeat(count) { seq ->
            buffer.writeInt(FRAME)
            buffer.writeLong(seq.toLong())
            repeat(13) { buffer.writeInt(0) }
        }
        buffer.resetForRead()
        return buffer
    }

    private fun receive(
        lent: PlatformBuffer,
        view: LoopView,
        copyInto: PlatformBuffer,
    ): () -> Unit =
        {
            var sum = 0L
            lent.position(0)
            while (lent.remaining() >= FRAME) {
                val start = lent.position()
                val limit = lent.limit()
                lent.setLimit(start + FRAME)
                view.lend(lent)
                try {
                    view.readInt()
                    sum += view.readLong()
                    view.position(view.position() + 52)
                    // The same frame again as one bulk copy: the path a codec that copies its bytes out takes.
                    view.position(start)
                    copyInto.resetForWrite()
                    copyInto.write(view)
                } finally {
                    view.end()
                }
                lent.setLimit(limit)
                lent.position(start + FRAME)
            }
            if (sum == -1L) error("keeps the loop")
        }

    @Test
    fun aViewFrameDecodedAndCopiedAllocatesNothing() {
        for (factory in listOf(BufferFactory.Default, BufferFactory.managed())) {
            val lent = frames(factory, 1_000)
            val view = LoopView()
            val copyInto = BufferFactory.Default.allocate(FRAME.bytes)
            val cycle = receive(lent, view, copyInto)
            repeat(300) { cycle() }
            assertEquals(0L, fewestBytesOver8Rounds(cycle), "$factory: 1,000 frames through the view allocated")
        }
    }

    private companion object {
        const val FRAME = 64
    }
}
