package com.ditchoom.buffer.codec.test.protocols.simple

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.test.PeekOutcome
import com.ditchoom.buffer.codec.test.assertRange
import com.ditchoom.buffer.codec.test.peekOutcome
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import com.ditchoom.buffer.writeString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * + 3.5 doctrine vector. Validates the dotted-form
 * `@When("flags.want")` resolver against the value-class field
 * `flags: SmallFlags`, composed with `@LengthPrefixed val: String?`
 * as the bound (inner) shape: round-trip across both predicate
 * values, encoder zero-byte skip when predicate false (entire slot
 * including the length prefix), decoder nullness round-trip,
 * a size range per value, and
 * `peekFrameSize` walking from `NeedsMoreData` to `Complete` via
 * drip-feeding the flags byte and the conditional length-prefixed
 * body.
 */
class WithFlagPayloadCodecTest {
    @Test
    fun roundTripsPredicateTrueWithBody() {
        val payload = "hi"
        roundTrip(
            WithFlagPayload(flags = SmallFlags.WANT, payload = payload),
            expectedTotalBytes = 1 + 2 + payload.encodeToByteArray().size,
        )
    }

    @Test
    fun roundTripsPredicateTrueWithEmptyBody() {
        roundTrip(
            WithFlagPayload(flags = SmallFlags.WANT, payload = ""),
            expectedTotalBytes = 1 + 2,
        )
    }

    @Test
    fun roundTripsPredicateFalse() {
        roundTrip(WithFlagPayload(flags = SmallFlags.NONE), expectedTotalBytes = 1)
    }

    @Test
    fun encodePredicateFalseWritesOnlyTheFlagsByte() {
        val buf = encode(WithFlagPayload(flags = SmallFlags.NONE))
        assertEquals(1, buf.position(), "predicate-false encode writes only the flags byte (no prefix slot)")
        buf.resetForRead()
        assertEquals(0.toByte(), buf.readByte(), "SmallFlags(0) encodes to 0x00")
    }

    @Test
    fun encodePredicateTrueWritesFlagsThenPrefixedBody() {
        val buf = encode(WithFlagPayload(flags = SmallFlags.WANT, payload = "hi"))
        assertEquals(5, buf.position(), "predicate-true encode writes 1 (flags) + 2 (prefix) + 2 (body)")
        buf.resetForRead()
        assertEquals(1.toByte(), buf.readByte(), "SmallFlags(1) encodes to 0x01")
        assertEquals(2.toShort(), buf.readShort(), "length prefix is 2 (big-endian)")
        assertEquals('h'.code.toByte(), buf.readByte())
        assertEquals('i'.code.toByte(), buf.readByte())
    }

    @Test
    fun decodePredicateFalseLeavesPayloadNull() {
        val buf = BufferFactory.Default.allocate(1.bytes)
        buf.writeByte(0)
        buf.resetForRead()
        val decoded = WithFlagPayloadCodec.decode(buf, DecodeContext.Empty)
        assertEquals(SmallFlags.NONE, decoded.flags)
        assertNull(decoded.payload)
    }

    @Test
    fun decodePredicateTrueReadsValueClassThenLengthPrefixedBody() {
        val buf = BufferFactory.Default.allocate(8.bytes)
        buf.writeByte(0x01.toByte())
        buf.writeShort(3.toShort())
        buf.writeString("hey")
        buf.resetForRead()
        val decoded = WithFlagPayloadCodec.decode(buf, DecodeContext.Empty)
        assertEquals(SmallFlags.WANT, decoded.flags)
        assertEquals("hey", decoded.payload)
    }

    @Test
    fun wireSizeIsBackPatch() {
        // Present, the string is its prefix and its CharWidth range; absent, nothing.
        assertRange(
            WithFlagPayloadCodec.wireSize(WithFlagPayload(flags = SmallFlags.WANT, payload = "hi"), EncodeContext.Empty),
            min = 5,
            max = 9,
        )
        assertEquals(WireSize.exact(1.bytes), WithFlagPayloadCodec.wireSize(WithFlagPayload(flags = SmallFlags.NONE), EncodeContext.Empty))
    }

    @Test
    fun peekFrameSizeNeedsMoreDataWhenEmpty() {
        val pool = BufferPool()
        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            assertEquals(PeekOutcome.NeedsMoreData, WithFlagPayloadCodec.peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    @Test
    fun peekFrameSizeCompletesAtOneByteWhenPredicateFalse() {
        val pool = BufferPool()
        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            val one = BufferFactory.Default.allocate(1.bytes)
            one.writeByte(0)
            one.resetForRead()
            stream.append(one)
            assertEquals(PeekOutcome.Complete(1), WithFlagPayloadCodec.peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    @Test
    fun peekFrameSizeWalksNeedsMoreDataToCompleteWhenPredicateTrue() {
        val pool = BufferPool()
        val original = WithFlagPayload(flags = SmallFlags.WANT, payload = "hi")
        val encoded = encode(original)
        encoded.resetForRead()
        val totalBytes = encoded.remaining()

        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            assertEquals(PeekOutcome.NeedsMoreData, WithFlagPayloadCodec.peekOutcome(stream))

            for (i in 0 until totalBytes - 1) {
                val one = BufferFactory.Default.allocate(1.bytes)
                one.writeByte(encoded.readByte())
                one.resetForRead()
                stream.append(one)
                assertEquals(
                    PeekOutcome.NeedsMoreData,
                    WithFlagPayloadCodec.peekOutcome(stream),
                    "after ${i + 1} bytes",
                )
            }
            val last = BufferFactory.Default.allocate(1.bytes)
            last.writeByte(encoded.readByte())
            last.resetForRead()
            stream.append(last)
            assertEquals(PeekOutcome.Complete(totalBytes), WithFlagPayloadCodec.peekOutcome(stream))

            val decoded =
                stream.readBufferScoped(totalBytes) {
                    WithFlagPayloadCodec.decode(this, DecodeContext.Empty)
                }
            assertEquals(original, decoded)
            assertEquals(0, stream.available(), "stream should be drained")
        } finally {
            stream.release()
            pool.trim()
        }
    }

    private fun roundTrip(
        original: WithFlagPayload,
        expectedTotalBytes: Int,
    ) {
        val buf = encode(original)
        assertEquals(expectedTotalBytes, buf.position(), "encode wrote $expectedTotalBytes bytes")
        buf.resetForRead()
        val decoded = WithFlagPayloadCodec.decode(buf, DecodeContext.Empty)
        assertEquals(original, decoded)
    }

    private fun encode(value: WithFlagPayload) =
        BufferFactory.Default
            .allocate(256.bytes)
            .also { WithFlagPayloadCodec.encode(it, value, EncodeContext.Empty) }
}
