package com.ditchoom.buffer.codec.test.protocols.simple

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.PeekOutcome
import com.ditchoom.buffer.codec.test.assertRange
import com.ditchoom.buffer.codec.test.peekOutcome
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Doctrine vector. Validates the sequential peek
 * walk and non-terminal `@LengthPrefixed val: String` support: two
 * consecutive LPS String fields round-trip correctly, encode
 * BackPatches both prefixes in sequence, decode reads both
 * sequentially, a range per value, and `peekFrameSize` walks both
 * variable-length bodies via the running offset.
 */
class TwoStringsCodecTest {
    @Test
    fun roundTripsTwoNonEmptyStrings() {
        roundTrip(TwoStrings("hi", "yo"), expectedTotalBytes = 2 + 2 + 2 + 2)
    }

    @Test
    fun roundTripsEmptyAndNonEmpty() {
        roundTrip(TwoStrings("", "yo"), expectedTotalBytes = 2 + 0 + 2 + 2)
    }

    @Test
    fun roundTripsNonEmptyAndEmpty() {
        roundTrip(TwoStrings("hi", ""), expectedTotalBytes = 2 + 2 + 2 + 0)
    }

    @Test
    fun roundTripsBothEmpty() {
        roundTrip(TwoStrings("", ""), expectedTotalBytes = 2 + 0 + 2 + 0)
    }

    @Test
    fun encodeWritesPrefixedBodiesInSequence() {
        val buf = encode(TwoStrings("hi", "yo"))
        assertEquals(8, buf.position(), "encode wrote 2+2 + 2+2 = 8 bytes")
        buf.resetForRead()
        assertEquals(2.toShort(), buf.readShort(), "first prefix")
        assertEquals('h'.code.toByte(), buf.readByte())
        assertEquals('i'.code.toByte(), buf.readByte())
        assertEquals(2.toShort(), buf.readShort(), "second prefix")
        assertEquals('y'.code.toByte(), buf.readByte())
        assertEquals('o'.code.toByte(), buf.readByte())
    }

    @Test
    fun wireSizeIsBackPatch() {
        // Each string is sized by its CharWidth; two empty ones are exactly the two prefixes.
        assertRange(TwoStringsCodec.wireSize(TwoStrings("hi", "yo"), EncodeContext.Empty), min = 8, max = 16)
        assertRange(TwoStringsCodec.wireSize(TwoStrings("", ""), EncodeContext.Empty), min = 4, max = 4)
    }

    @Test
    fun peekFrameSizeNeedsMoreDataWhenEmpty() {
        val pool = BufferPool()
        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            assertEquals(PeekOutcome.NeedsMoreData, TwoStringsCodec.peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    @Test
    fun peekFrameSizeWalksThroughBothVariableBodies() {
        val pool = BufferPool()
        val original = TwoStrings("hi", "world")
        val encoded = encode(original)
        encoded.resetForRead()
        val totalBytes = encoded.remaining()

        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            assertEquals(PeekOutcome.NeedsMoreData, TwoStringsCodec.peekOutcome(stream))

            for (i in 0 until totalBytes - 1) {
                val one = BufferFactory.Default.allocate(1.bytes)
                one.writeByte(encoded.readByte())
                one.resetForRead()
                stream.append(one)
                assertEquals(
                    PeekOutcome.NeedsMoreData,
                    TwoStringsCodec.peekOutcome(stream),
                    "after ${i + 1} bytes",
                )
            }
            val last = BufferFactory.Default.allocate(1.bytes)
            last.writeByte(encoded.readByte())
            last.resetForRead()
            stream.append(last)
            assertEquals(PeekOutcome.Complete(totalBytes), TwoStringsCodec.peekOutcome(stream))

            val decoded =
                stream.readBufferScoped(totalBytes) {
                    TwoStringsCodec.decode(this, DecodeContext.Empty)
                }
            assertEquals(original, decoded)
            assertEquals(0, stream.available(), "stream should be drained")
        } finally {
            stream.release()
            pool.trim()
        }
    }

    private fun roundTrip(
        original: TwoStrings,
        expectedTotalBytes: Int,
    ) {
        val buf = encode(original)
        assertEquals(expectedTotalBytes, buf.position(), "encode wrote $expectedTotalBytes bytes")
        buf.resetForRead()
        val decoded = TwoStringsCodec.decode(buf, DecodeContext.Empty)
        assertEquals(original, decoded)
    }

    private fun encode(value: TwoStrings) =
        BufferFactory.Default
            .allocate(256.bytes)
            .also { TwoStringsCodec.encode(it, value, EncodeContext.Empty) }
}
