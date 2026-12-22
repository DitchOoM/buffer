package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class FromOutsideTest {
    private fun bytesOf(write: (com.ditchoom.buffer.WriteBuffer) -> Unit): ByteArray {
        val buf = BufferFactory.Default.allocate(32.bytes)
        write(buf)
        buf.resetForRead()
        return ByteArray(buf.remaining()) { buf.readByte() }
    }

    private fun bufferOf(vararg wire: Int) =
        BufferFactory.Default.allocate(32.bytes).also { b ->
            wire.forEach { b.writeByte(it.toByte()) }
            b.resetForRead()
        }

    @Test
    fun encodeWritesOnlyTheWireFields() {
        val wire = bytesOf { SampleCodec.encode(it, Sample(SensorId(7), 1.0f, 3), EncodeContext.Empty) }
        // 1.0f = 3F800000, then the Short 0003. SensorId is not there.
        assertContentEquals(byteArrayOf(0x3F, 0x80.toByte(), 0, 0, 0, 3), wire)
        assertEquals(WireSize.exact(6.bytes), SampleCodec.wireSize)
    }

    @Test
    fun decodeTakesTheValueFromTheCaller() {
        val buf = bufferOf(0x3F, 0x80, 0, 0, 0, 3)
        val sample = SampleCodec.decode(buf, DecodeContext.Empty, sensor = SensorId(42))
        assertEquals(Sample(SensorId(42), 1.0f, 3), sample)
        assertEquals(0, buf.remaining())
    }

    @Test
    fun theSameBytesDecodeToWhateverTheCallerSays() {
        val a = SampleCodec.decode(bufferOf(0x3F, 0x80, 0, 0, 0, 3), DecodeContext.Empty, SensorId(1))
        val b = SampleCodec.decode(bufferOf(0x3F, 0x80, 0, 0, 0, 3), DecodeContext.Empty, SensorId(2))
        assertEquals(1, a.sensor.raw)
        assertEquals(2, b.sensor.raw)
        assertEquals(a.celsius, b.celsius)
    }

    @Test
    fun aNestedMessageAsksThroughItsOwner() {
        // id=0x0102, sample (1.0f, 3), nothing for region.
        val buf = bufferOf(1, 2, 0x3F, 0x80, 0, 0, 0, 3)
        val tagged = TaggedCodec.decode(buf, DecodeContext.Empty, region = 9u, sensor = SensorId(5))
        assertEquals(Tagged(0x0102u, Sample(SensorId(5), 1.0f, 3), 9u), tagged)
        val wire = bytesOf { TaggedCodec.encode(it, tagged, EncodeContext.Empty) }
        assertContentEquals(byteArrayOf(1, 2, 0x3F, 0x80.toByte(), 0, 0, 0, 3), wire)
    }

    @Test
    fun aSharedNameIsOneParameter() {
        val buf = bufferOf(0x3F, 0x80, 0, 0, 0, 3, 7)
        val shared = SharedCodec.decode(buf, DecodeContext.Empty, sensor = SensorId(8))
        assertEquals(SensorId(8), shared.sensor)
        assertEquals(SensorId(8), shared.sample.sensor)
        assertEquals(7u.toUByte(), shared.tail)
    }

    @Test
    fun aBodyWithItsOwnCodecKeepsItAndTheEnvelopeTakesTheOutsideValue() {
        val wire = bytesOf { AlertCodec.encode(it, Alert(SensorId(1), TextBody("hot")), EncodeContext.Empty) }
        assertContentEquals("hot".encodeToByteArray(), wire)
        val buf = bufferOf('h'.code, 'o'.code, 't'.code)
        assertEquals(Alert(SensorId(9), TextBody("hot")), AlertCodec.decode(buf, DecodeContext.Empty, id = SensorId(9)))
    }

    @Test
    fun aJsonBodyAndATopicIdRoundTripWithTheRealJsonCodec() {
        val message = SensorMessage(SensorId(4), SensorReading(21.5, "ok"))
        val wire = bytesOf { SensorMessageCodec.encode(it, message, EncodeContext.Empty) }
        assertEquals("""{"celsius":21.5,"note":"ok"}""", wire.decodeToString())
        val buf = BufferFactory.Default.allocate(64.bytes)
        wire.forEach { buf.writeByte(it) }
        buf.resetForRead()
        assertEquals(message.reading, SensorMessageCodec.decode(buf, DecodeContext.Empty, sensor = SensorId(4)).reading)
        // The same bytes under another topic: the id is the caller's, not the payload's.
        buf.position(0)
        assertEquals(SensorId(77), SensorMessageCodec.decode(buf, DecodeContext.Empty, sensor = SensorId(77)).sensor)
    }
}
