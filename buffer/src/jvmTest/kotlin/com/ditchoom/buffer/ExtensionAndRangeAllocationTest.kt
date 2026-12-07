package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * B1 prototype gates: the moved derived reads/writes (now top-level extensions) and the ByteRange view
 * allocate nothing in steady state. Runs under C2 (jvmTest) and C1 (-PbufferTestJvmArgs=-XX:TieredStopAtLevel=1).
 */
class ExtensionAndRangeAllocationTest {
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

    private val direct = BufferFactory.Default.allocate(2048)
    private val heap = BufferFactory.managed().allocate(2048)
    private val out = BufferFactory.Default.allocate(4096)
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

    @Test
    fun byteRangeViewsAllocateNothing() {
        direct.resetForWrite()
        repeat(1024) { direct.writeByte(it.toByte()) }
        val views = {
            direct.position(0)
            direct.setLimit(1024)
            out.resetForWrite()
            for (i in 0 until 4) {
                val r = direct.readRange(256)
                out.writeInt(r.length)
                out.write(direct, r)
                sink += direct.withRange(r) { it.readInt().toLong() }
            }
        }
        val bytes = fewestBytesOver8Rounds(views)
        assertEquals(0L, bytes, "four ByteRange views allocated $bytes B")
        assertEquals(4 * 260, out.position())
    }
}
