package com.ditchoom.buffer.codec.test.alloc

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.protocols.packed.Reading
import com.ditchoom.buffer.codec.test.protocols.packed.ReadingCodec
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A `@Packed` value is 0 bytes to build, to read a part from, to encode and to decode, once warm.
 * Measured with the thread's own allocated-bytes counter over a million operations each; the bound
 * leaves room for the measuring calls only. Runs under C2, under C1 only
 * (`-PcodecTestJvmArgs=-XX:TieredStopAtLevel=1`) and with escape analysis off
 * (`jvmTestNoEscapeAnalysis`), so a zero cannot come from C2 removing a box.
 */
class PackedAllocationTest {
    private val buffer = BufferFactory.Default.allocate(16.bytes)
    private var sink = 0L

    // inline: a lambda returning Long would box its result and the measurement would count the harness.
    private inline fun measure(block: (Int) -> Long): Long {
        val mx =
            java.lang.management.ManagementFactory
                .getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        repeat(WARMUP) { sink += block(it) }
        val before = mx.getThreadAllocatedBytes(id)
        for (i in 0 until ITERATIONS) sink += block(i)
        return mx.getThreadAllocatedBytes(id) - before
    }

    private fun assertZero(
        what: String,
        bytes: Long,
    ) = assertTrue(bytes < BOUND, "$what allocated $bytes bytes over $ITERATIONS operations")

    @Test
    fun buildReadEncodeDecodeAllocateNothing() {
        assertZero("build", measure { Reading(1.5f, it.toShort(), 3).bits })
        val r = Reading(21.5f, 90, 3)
        assertZero("read a part", measure { (r.celsius.toRawBits() + r.seconds + r.sensor).toLong() })
        assertZero(
            "encode",
            measure {
                buffer.resetForWrite()
                ReadingCodec.encode(buffer, Reading(1.5f, it.toShort(), 3), EncodeContext.Empty)
                buffer.position().toLong()
            },
        )
        buffer.resetForWrite()
        ReadingCodec.encode(buffer, r, EncodeContext.Empty)
        assertZero(
            "decode",
            measure {
                buffer.resetForRead()
                ReadingCodec.decode(buffer, DecodeContext.Empty).bits
            },
        )
        assertTrue(sink != 1L)
    }

    private companion object {
        const val WARMUP = 300_000
        const val ITERATIONS = 1_000_000
        const val BOUND = 4096L
    }
}
