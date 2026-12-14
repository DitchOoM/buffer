package com.ditchoom.buffer.codec.test.protocols.http3fc

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The length codec says what it knows: the type's range is a QUIC varint's one to eight bytes, no longer "nothing known", and
 * every value's encoding lies inside it and inside the exact range it reports for that value. Values are drawn from every
 * prefix class, with the class edges forced in.
 */
class Http3FcLengthRangeTest {
    private val random = Random(0x1E46)

    @Test
    fun theTypeRangeIsOneToEightBytesNotNothingKnown() {
        assertEquals(WireSize.between(1.bytes, 8.bytes), Http3FcLengthCodec.wireSize)
    }

    @Test
    fun everyEncodedLengthLiesInsideTheTypeRangeAndEqualsTheValueRange() {
        val values = EDGES + List(2_000) { sample() }
        for (value in values) {
            val buffer = BufferFactory.Default.allocate(16.bytes)
            Http3FcLengthCodec.encode(buffer, value, EncodeContext.Empty)
            val written = buffer.position()
            val forValue = Http3FcLengthCodec.wireSize(value, EncodeContext.Empty)
            assertTrue(forValue.isExact, "$value: ${forValue}")
            assertEquals(written, forValue.min.toIntClamped(), "value $value")
            val inside = Http3FcLengthCodec.wireSize
            assertTrue(written >= inside.min.toIntClamped(), "value $value wrote $written under ${inside.min}")
            assertTrue(written <= 8, "value $value wrote $written over 8")
        }
    }

    private fun sample(): UInt =
        when (random.nextInt(4)) {
            0 -> random.nextInt(0, 64).toUInt()
            1 -> random.nextInt(64, 16_384).toUInt()
            2 -> random.nextInt(16_384, 1 shl 30).toUInt()
            else -> random.nextLong(1L shl 30, UInt.MAX_VALUE.toLong() + 1).toUInt()
        }

    private companion object {
        val EDGES = listOf(0u, 63u, 64u, 16_383u, 16_384u, (1u shl 30) - 1u, 1u shl 30, UInt.MAX_VALUE)
    }
}
