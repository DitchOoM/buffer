package com.ditchoom.buffer.codec.test.alloc

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.protocols.outside.Sample
import com.ditchoom.buffer.codec.test.protocols.outside.SampleCodec
import com.ditchoom.buffer.codec.test.protocols.outside.SensorId
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Handing a `@FromOutside` value to `decode` is free: a value class passes as its primitive, so a decode
 * that takes one allocates nothing more than any other decode (measured here as the whole message: 0 bytes
 * per round over a million, apart from the message object itself, which this data class does allocate, so
 * the bound is the object's own size per decode and nothing for the value). Runs under C2, C1 and without
 * escape analysis like [PackedAllocationTest].
 */
class OutsideAllocationTest {
    private val buffer = BufferFactory.Default.allocate(16.bytes)
    private var sink = 0L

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

    @Test
    fun encodeAllocatesNothingAndDecodeOnlyTheMessage() {
        val sample = Sample(SensorId(7), 1.5f, 3)
        val encode =
            measure {
                buffer.resetForWrite()
                SampleCodec.encode(buffer, sample, EncodeContext.Empty)
                buffer.position().toLong()
            }
        assertTrue(encode < BOUND, "encode allocated $encode bytes over $ITERATIONS operations")
        buffer.resetForWrite()
        SampleCodec.encode(buffer, sample, EncodeContext.Empty)
        // The Sample object is the one allocation a decode makes; the outside value adds none. Without
        // escape analysis a Sample is 24 bytes (header 12, SensorId 4, Float 4, Short 2, padding).
        val decode =
            measure {
                buffer.resetForRead()
                SampleCodec.decode(buffer, DecodeContext.Empty, SensorId(it)).seconds.toLong()
            }
        val perOperation = decode / ITERATIONS
        assertTrue(perOperation <= SAMPLE_BYTES, "decode allocated $perOperation bytes per operation, more than the Sample itself")
        assertTrue(sink != 1L)
    }

    private companion object {
        const val WARMUP = 300_000
        const val ITERATIONS = 1_000_000
        const val BOUND = 4096L
        const val SAMPLE_BYTES = 24L
    }
}
