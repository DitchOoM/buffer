package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The built-in scalar codecs round-trip every boundary of their encoding, in both byte orders. */
class ScalarCodecTest {
    private val orders = listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)

    private fun buffer(
        order: ByteOrder,
        size: Int = 32,
    ): PlatformBuffer = BufferFactory.managed().allocate(size.bytes, order)

    private fun IntScalarCodec.roundTrip(
        value: Int,
        bufferOrder: ByteOrder,
    ): Int {
        val b = buffer(bufferOrder)
        writeInt(b, value)
        assertEquals(intSize(value), b.position(), "bytes written")
        b.resetForRead()
        val read = readInt(b)
        assertEquals(0, b.remaining(), "bytes left")
        return read
    }

    @Test
    fun fixedIntsRoundTripTheirBoundariesInEveryOrderCombination() {
        for (codecOrder in orders) {
            for (bufferOrder in orders) {
                val cases =
                    listOf(
                        FixedIntCodec.uint8 to listOf(0, 1, 127, 128, 255),
                        FixedIntCodec.int8 to listOf(-128, -1, 0, 127),
                        FixedIntCodec.uint16(codecOrder) to listOf(0, 1, 0x7FFF, 0x8000, 0xFFFF),
                        FixedIntCodec.int16(codecOrder) to listOf(-32768, -1, 0, 32767),
                        FixedIntCodec.uint24(codecOrder) to listOf(0, 1, 0x7FFFFF, 0x800000, 0xFFFFFF),
                        FixedIntCodec.int24(codecOrder) to listOf(-0x800000, -1, 0, 0x7FFFFF),
                        FixedIntCodec.int32(codecOrder) to listOf(Int.MIN_VALUE, -1, 0, 1, Int.MAX_VALUE),
                    )
                for ((codec, values) in cases) {
                    for (v in values) {
                        val read = codec.roundTrip(v, bufferOrder)
                        if (read !=
                            v
                        ) {
                            throw AssertionError("$v read back as $read ($codecOrder codec, $bufferOrder buffer, ${codec.wireSize})")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun aFixedIntWritesTheBytesOfItsOwnOrderWhateverTheBufferIs() {
        for (bufferOrder in orders) {
            val big = buffer(bufferOrder)
            FixedIntCodec.uint16(ByteOrder.BIG_ENDIAN).writeInt(big, 0x0102)
            val little = buffer(bufferOrder)
            FixedIntCodec.uint24(ByteOrder.LITTLE_ENDIAN).writeInt(little, 0x010203)
            big.resetForRead()
            little.resetForRead()
            assertEquals(listOf<Byte>(1, 2), listOf(big.readByte(), big.readByte()))
            assertEquals(listOf<Byte>(3, 2, 1), listOf(little.readByte(), little.readByte(), little.readByte()))
        }
    }

    @Test
    fun fixedLongsRoundTrip() {
        for (codecOrder in orders) {
            for (bufferOrder in orders) {
                for (v in listOf(0L, 1L, 0x7FFFFFFFL, 0x80000000L, 0xFFFFFFFFL)) {
                    val codec = FixedLongCodec.uint32(codecOrder)
                    val b = buffer(bufferOrder)
                    codec.writeLong(b, v)
                    b.resetForRead()
                    assertEquals(v, codec.readLong(b))
                }
                for (v in listOf(Long.MIN_VALUE, -1L, 0L, 1L, Long.MAX_VALUE)) {
                    val codec = FixedLongCodec.int64(codecOrder)
                    val b = buffer(bufferOrder)
                    codec.writeLong(b, v)
                    b.resetForRead()
                    assertEquals(v, codec.readLong(b))
                }
            }
        }
    }

    @Test
    fun floatsRoundTripAndKeepTheirBitPatterns() {
        for (codecOrder in orders) {
            for (bufferOrder in orders) {
                for (v in listOf(0f, -0f, 1.5f, Float.MAX_VALUE, Float.NEGATIVE_INFINITY, Float.MIN_VALUE)) {
                    val b = buffer(bufferOrder)
                    val codec = FixedFloatCodec.float32(codecOrder)
                    codec.encode(b, v, EncodeContext.Empty)
                    b.resetForRead()
                    assertEquals(v.toRawBits(), codec.decode(b, DecodeContext.Empty).toRawBits())
                }
                for (v in listOf(0.0, -0.0, 1.5, Double.MAX_VALUE, Double.POSITIVE_INFINITY, Double.MIN_VALUE)) {
                    val b = buffer(bufferOrder)
                    val codec = FixedFloatCodec.float64(codecOrder)
                    codec.encode(b, v, EncodeContext.Empty)
                    b.resetForRead()
                    assertEquals(v.toRawBits(), codec.decode(b, DecodeContext.Empty).toRawBits())
                }
            }
        }
    }

    @Test
    fun aScalarsRangeIsStaticAndItsPerValueSizeIsExactAndInsideIt() {
        assertEquals(WireSize.exact(3.bytes), FixedIntCodec.uint24(ByteOrder.BIG_ENDIAN).wireSize)
        assertEquals(WireSize.exact(8.bytes), FixedLongCodec.int64(ByteOrder.BIG_ENDIAN).wireSize)
        assertEquals(WireSize.exact(4.bytes), FixedFloatCodec.float32(ByteOrder.BIG_ENDIAN).wireSize)
        assertEquals(WireSize.between(1.bytes, 4.bytes), Leb128IntCodec(4.bytes).wireSize)
        assertEquals(WireSize.exact(1.bytes), Leb128IntCodec(1.bytes).wireSize)
        assertEquals(WireSize.between(1.bytes, 9.bytes), Leb128LongCodec(9.bytes).wireSize)
        assertEquals(WireSize.exact(2.bytes), FixedIntCodec.int16(ByteOrder.BIG_ENDIAN).wireSize(7, EncodeContext.Empty))
        assertEquals(3.bytes, FixedIntCodec.int24(ByteOrder.BIG_ENDIAN).sizeOf(7))
        assertEquals(16.bytes, Leb128IntCodec(4.bytes).max + 12.bytes)
        assertEquals(4.bytes, Leb128IntCodec(4.bytes).max)
    }

    // ===== LEB128 =====

    /** The widest value of each LEB128 width: 2^(7w) - 1, the boundary where the next width starts. */
    private val intBoundaries = listOf(0, 1, 127, 128, 16_383, 16_384, 2_097_151, 2_097_152, 268_435_455)

    @Test
    fun leb128IntRoundTripsEveryWidthBoundaryNearAndFarFromTheBufferEnd() {
        for (bufferOrder in orders) {
            for (maxBytes in 1..4) {
                val codec = Leb128IntCodec(maxBytes.bytes)
                val limit = (1 shl (7 * maxBytes)) - 1
                for (v in intBoundaries.filter { it <= limit }) {
                    // Exactly the bytes it needs (the narrow path), then with room after it (the wide path).
                    for (slack in listOf(0, 3, 16)) {
                        val width = codec.intSize(v)
                        val b = buffer(bufferOrder, width + slack)
                        codec.writeInt(b, v)
                        assertEquals(width, b.position())
                        b.resetForRead()
                        b.setLimit(b.capacity)
                        val read = codec.readInt(b)
                        if (read != v) throw AssertionError("$v read back as $read (width $width, slack $slack, $bufferOrder)")
                        assertEquals(width, b.position(), "consumed")
                    }
                }
            }
        }
    }

    @Test
    fun leb128IntWideReadAgreesWithTheByteAtATimeReferenceOnRandomValues() {
        val random = Random(42)
        val codec = Leb128IntCodec(4.bytes)
        for (bufferOrder in orders) {
            repeat(2_000) {
                val v = random.nextInt(0, 268_435_456)
                val b = buffer(bufferOrder, 8)
                codec.writeInt(b, v)
                b.resetForRead()
                val width = codec.intSize(v)
                var reference = 0
                for (i in 0 until width) reference = reference or ((b.get(i).toInt() and 0x7F) shl (7 * i))
                assertEquals(reference, v)
                b.setLimit(8)
                if (codec.readInt(b) != v) throw AssertionError("$v read back wrong")
            }
        }
    }

    @Test
    fun leb128LongRoundTripsEveryWidthBoundary() {
        val boundaries = (0..8).flatMap { w -> listOf((1L shl (7 * w)) - 1, 1L shl (7 * w)) }.filter { it >= 0 } + listOf(Long.MAX_VALUE)
        for (bufferOrder in orders) {
            val codec = Leb128LongCodec(9.bytes)
            for (v in boundaries) {
                for (slack in listOf(0, 1, 7, 16)) {
                    val width = codec.longSize(v)
                    val b = buffer(bufferOrder, width + slack)
                    codec.writeLong(b, v)
                    assertEquals(width, b.position())
                    b.resetForRead()
                    b.setLimit(b.capacity)
                    val read = codec.readLong(b)
                    if (read != v) throw AssertionError("$v read back as $read (width $width, slack $slack, $bufferOrder)")
                    assertEquals(width, b.position(), "consumed")
                }
            }
        }
    }

    @Test
    fun leb128WidthsAreTheMinimalOnes() {
        val int = Leb128IntCodec(4.bytes)
        assertEquals(listOf(1, 1, 2, 2, 3, 3, 4), listOf(0, 127, 128, 16_383, 16_384, 2_097_151, 2_097_152).map(int::intSize))
        assertEquals(4, int.intSize(268_435_455))
        assertEquals(9, Leb128LongCodec(9.bytes).longSize(Long.MAX_VALUE))
    }

    @Test
    fun aValueTooWideForTheMaximumOrNegativeIsATypedEncodeFailure() {
        val narrow = Leb128IntCodec(2.bytes)
        assertEquals(2, narrow.intSize(16_383))
        assertEquals(16_384L, assertFailsWith<Leb128ValueException> { narrow.intSize(16_384) }.value)
        assertEquals(2.bytes, assertFailsWith<Leb128ValueException> { narrow.intSize(16_384) }.maxBytes)
        assertFailsWith<Leb128ValueException> { Leb128IntCodec(4.bytes).intSize(-1) }
        assertFailsWith<Leb128ValueException> { Leb128LongCodec(9.bytes).longSize(-1) }
        val b = buffer(ByteOrder.BIG_ENDIAN)
        assertFailsWith<Leb128ValueException> { narrow.writeInt(b, 20_000) }
        assertEquals(0, b.position(), "nothing written")
    }

    @Test
    fun aSequenceLongerThanTheMaximumIsRejectedWhereverItEnds() {
        for (slack in listOf(0, 8)) {
            val b = buffer(ByteOrder.BIG_ENDIAN, 5 + slack)
            for (i in 0 until 4) b.writeByte(0x81.toByte())
            b.writeByte(0x01)
            b.resetForRead()
            b.setLimit(b.capacity)
            val failure = assertFailsWith<Leb128OverlongException> { Leb128IntCodec(4.bytes).readInt(b) }
            assertEquals(4.bytes, failure.maxBytes)
            assertEquals(0, failure.bufferPosition)
        }
        // Within its own maximum a non-minimal sequence is still a value.
        val b = buffer(ByteOrder.BIG_ENDIAN, 8)
        b.writeByte(0x80.toByte())
        b.writeByte(0x00)
        b.resetForRead()
        b.setLimit(8)
        assertEquals(0, Leb128IntCodec(2.bytes).readInt(b))
        // A 2-byte codec stops a 3-byte sequence.
        val c = buffer(ByteOrder.BIG_ENDIAN, 8)
        c.writeByte(0x80.toByte())
        c.writeByte(0x80.toByte())
        c.writeByte(0x01)
        c.resetForRead()
        c.setLimit(8)
        assertFailsWith<Leb128OverlongException> { Leb128IntCodec(2.bytes).readInt(c) }
    }

    @Test
    fun aLongSequencePastNineBytesIsRejected() {
        val b = buffer(ByteOrder.BIG_ENDIAN, 16)
        repeat(10) { b.writeByte(0xFF.toByte()) }
        b.resetForRead()
        b.setLimit(16)
        assertFailsWith<Leb128OverlongException> { Leb128LongCodec(9.bytes).readLong(b) }
    }

    @Test
    fun theWidthOfACodecIsValidated() {
        assertEquals(0.bytes, assertFailsWith<InvalidLeb128WidthException> { Leb128IntCodec(0.bytes) }.maxBytes)
        assertEquals(5.bytes, assertFailsWith<InvalidLeb128WidthException> { Leb128IntCodec(5.bytes) }.maxBytes)
        assertEquals(9.bytes, assertFailsWith<InvalidLeb128WidthException> { Leb128LongCodec(10.bytes) }.limit)
    }

    @Test
    fun aScalarIsABoundedCodecAndAnythingBoundedCanBeAsked() {
        val codec: BoundedCodec<Int> = Leb128IntCodec(3.bytes)
        assertEquals(3.bytes, codec.max)
        assertTrue(UnsignedVarIntCodec.bounded() === UnsignedVarIntCodec)
        assertEquals(5.bytes, UnsignedVarIntCodec.max)
        assertEquals(100.bytes, FillerCodec(WireSize.between(1.bytes, 100.bytes)).bounded().max)
        assertEquals(7.bytes, FillerCodec(WireSize.exact(7.bytes)).bounded().max)
        assertEquals(9.bytes, FillerCodec(WireSize.atMost(9.bytes)).bounded().max)
        val unbounded = assertFailsWith<UnboundedCodecException> { FillerCodec(WireSize.atLeast(3.bytes)).bounded() }
        assertEquals(3.bytes, unbounded.min)
        assertFailsWith<UnboundedCodecException> { FillerCodec(WireSize.atLeast(0.bytes)).bounded() }
    }
}
