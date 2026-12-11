package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * B1 gates: the moved derived reads/writes (now top-level extensions) allocate nothing in steady
 * state. Runs under C2 (jvmTest) and C1 (-PbufferTestJvmArgs=-XX:TieredStopAtLevel=1).
 */
class ExtensionAllocationTest {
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

    private val direct = BufferFactory.Default.allocate(2048.bytes)
    private val heap = BufferFactory.managed().allocate(2048.bytes)
    private var sink = 0L

    private fun unsignedRoundTrip(b: PlatformBuffer) {
        b.resetForWrite()
        for (i in 0 until 64) {
            b.writeUByte(i.toUByte())
            b.writeUShort(i.toUShort())
            b.writeUInt(i.toUInt())
            b.writeULong(i.toULong())
            b.writeNumberOfByteSize(i.toLong(), 3)
        }
        b.resetForRead()
        var s = 0L
        for (i in 0 until 64) {
            s += b.readUByte().toLong() + b.readUShort().toLong() + b.readUInt().toLong() + b.readULong().toLong()
            s += b.readNumberWithByteSize(3)
        }
        s += b.indexOf(63, aligned = false) + b.getUnsignedShort(2).toLong()
        sink += s
    }

    @Test
    fun movedExtensionsAllocateNothingOnDirect() {
        val bytes = fewestBytesOver8Rounds { unsignedRoundTrip(direct) }
        assertEquals(0L, bytes, "extension reads/writes on Default allocated $bytes B")
    }

    @Test
    fun movedExtensionsAllocateNothingOnHeap() {
        val bytes = fewestBytesOver8Rounds { unsignedRoundTrip(heap) }
        assertEquals(0L, bytes, "extension reads/writes on managed allocated $bytes B")
    }
}
