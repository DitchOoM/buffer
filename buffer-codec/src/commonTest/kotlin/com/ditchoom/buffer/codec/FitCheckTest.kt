package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** An atomic unit goes out whole or not at all: the range decides, and nothing partial is ever visible. */
class FitCheckTest {
    private fun room(bytes: Int) = BufferFactory.managed().allocate(bytes.bytes)

    private data class Outcome(
        val written: Long,
        val minOrRoom: Pair<Long, Long>?,
    )

    private fun Fit.outcome(): Outcome =
        fold(
            written = { Outcome(it.inWholeBytes, null) },
            tooLarge = { min, room -> Outcome(-1, min.inWholeBytes to room.inWholeBytes) },
        )

    @Test
    fun aMaximumThatFitsIsWrittenWithoutAnyOverflowGuard() {
        val buffer = room(100)
        val codec = FillerCodec(WireSize.between(10.bytes, 80.bytes))
        assertEquals(Outcome(60, null), codec.encodeIfFits(buffer, 60).outcome())
        assertEquals(60, buffer.position())
    }

    @Test
    fun aMinimumOverTheRoomIsTooLargeWithoutEncodingAnything() {
        val buffer = room(10)
        val codec = FillerCodec(WireSize.between(20.bytes, 80.bytes))
        assertEquals(Outcome(-1, 20L to 10L), codec.encodeIfFits(buffer, 30).outcome())
        assertEquals(0, codec.encodes)
        assertEquals(0, buffer.position())
    }

    @Test
    fun aValueBetweenMinimumAndMaximumIsEncodedIntoTheRoomAndRestoredWhenItOverflows() {
        val buffer = room(32)
        buffer.writeInt(7)
        val codec = FillerCodec(WireSize.between(4.bytes, 1000.bytes))
        // 40 bytes into 28 left: the range could not tell, so it is tried, and the position goes back.
        assertEquals(Outcome(-1, 4L to 28L), codec.encodeIfFits(buffer, 40).outcome())
        assertEquals(1, codec.encodes)
        assertEquals(4, buffer.position())
        // The same unit, smaller, now fits in the same buffer: nothing partial was left behind.
        assertEquals(Outcome(20, null), codec.encodeIfFits(buffer, 20).outcome())
        assertEquals(24, buffer.position())
        buffer.resetForRead()
        assertEquals(7, buffer.readInt())
        for (i in 0 until 20) assertEquals((i % 127).toByte(), buffer.readByte())
    }

    @Test
    fun theValueNarrowsTheRangeBeforeTheRoomIsChecked() {
        val buffer = room(10)
        // Statically 0..1000, but this value is exact 5: it fits though its type's maximum would not.
        val codec = FillerCodec(WireSize.atMost(1000.bytes)) { WireSize.exact(it.bytes) }
        assertEquals(Outcome(5, null), codec.encodeIfFits(buffer, 5).outcome())
        assertEquals(Outcome(-1, 11L to 5L), codec.encodeIfFits(buffer, 11).outcome())
    }

    @Test
    fun anOpenEndedValueIsEncodedIntoTheRoom() {
        val buffer = room(16)
        val codec = FillerCodec(WireSize.atLeast(1.bytes))
        assertEquals(Outcome(16, null), codec.encodeIfFits(buffer, 16).outcome())
        assertEquals(Outcome(-1, 1L to 0L), codec.encodeIfFits(buffer, 1).outcome())
    }

    @Test
    fun writtenOrThrowCarriesTheCounts() {
        val buffer = room(4)
        val codec = FillerCodec(WireSize.between(10.bytes, 20.bytes))
        val failure = assertFailsWith<UnitTooLargeException> { codec.encodeIfFits(buffer, 15).writtenOrThrow() }
        assertEquals(10.bytes, failure.min)
        assertEquals(4.bytes, failure.room)
        assertEquals(3.bytes, FillerCodec(WireSize.exact(3.bytes)).encodeIfFits(room(8), 3).writtenOrThrow())
    }
}
