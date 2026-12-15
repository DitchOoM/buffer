package com.ditchoom.buffer.codec.test.protocols.mqtt

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.PeekOutcome
import com.ditchoom.buffer.codec.test.peekOutcome
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import com.ditchoom.buffer.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * MQTT v3.1.1 §3.4 PUBACK packet.
 * Fixed-shape 4-byte ack: header `0x40` + remainingLength=2 +
 * packetIdentifier (UShort BE). Drives the per-variant `MqttPacketPubAckCodec`
 * object emitted by the dispatcher (option 1 from the brief).
 */
class MqttPubAckCodecTest {
    @Test
    fun encodesByteExact() {
        val msg =
            MqttPacket.PubAck(
                header = MqttFixedHeader(0x40u),
                packetIdentifier = 0x1234u,
            )
        val expected = byteArrayOf(0x40, 0x02, 0x12, 0x34)
        encodeAndAssertBytes(msg, expected)
    }

    @Test
    fun decodesFromSpecBytes() {
        val wire = byteArrayOf(0x40, 0x02, 0x12, 0x34)
        val buf = bigEndianBufferOf(wire)
        val decoded = MqttPacketPubAckCodec.decode(buf, DecodeContext.Empty)
        assertEquals(MqttFixedHeader(0x40u), decoded.header)
        assertEquals(0x1234u.toUShort(), decoded.packetIdentifier)
    }

    @Test
    fun decodeRespectsRemainingLengthBoundEvenWithTrailingBytes() {
        val wire =
            byteArrayOf(
                0x40,
                0x02,
                0x00,
                0x01,
                // Trailing bytes (would be the next MQTT packet)
                0xC0.toByte(),
                0x00,
                0xDE.toByte(),
                0xAD.toByte(),
            )
        val buf = bigEndianBufferOf(wire)
        MqttPacketPubAckCodec.decode(buf, DecodeContext.Empty)
        assertEquals(4, buf.position(), "decode advanced exactly through PUBACK")
        assertEquals(4, buf.remaining(), "trailing 4 bytes left in buffer for next packet")
    }

    @Test
    fun decodeRestoresBufferLimitAfterCompletion() {
        val buf = BufferFactory.Default.allocate(16.bytes, ByteOrder.BIG_ENDIAN)
        buf.writeByte(0x40)
        buf.writeByte(0x02)
        buf.writeShort(0x0001.toShort())
        buf.resetForRead()
        val originalLimit = buf.limit()
        MqttPacketPubAckCodec.decode(buf, DecodeContext.Empty)
        assertEquals(originalLimit, buf.limit(), "decode restored the outer limit")
    }

    @Test
    fun roundTripsSpecExample() {
        val original =
            MqttPacket.PubAck(
                header = MqttFixedHeader(0x40u),
                packetIdentifier = 0xCAFEu,
            )
        val buf = encode(original)
        assertEquals(original, MqttPacketPubAckCodec.decode(buf, DecodeContext.Empty))
    }

    @Test
    fun decodeRejectsMalformedVarInt() {
        // 5 bytes all with continuation bit — exceeds 4-byte var-int max.
        val wire =
            byteArrayOf(
                0x40,
                0x80.toByte(),
                0x80.toByte(),
                0x80.toByte(),
                0x80.toByte(),
                0x80.toByte(),
            )
        val buf = bigEndianBufferOf(wire)
        val ex =
            assertFailsWith<DecodeException> {
                MqttPacketPubAckCodec.decode(buf, DecodeContext.Empty)
            }
        assertEquals("MqttRemainingLength", ex.fieldPath)
    }

    @Test
    fun peekFrameSizeWalksDripFed() {
        val pool = BufferPool()
        val original = MqttPacket.PubAck(packetIdentifier = 0x0042u)
        val encoded = encode(original)
        val totalBytes = encoded.remaining()
        assertEquals(4, totalBytes)

        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            for (i in 0 until totalBytes - 1) {
                val one = BufferFactory.Default.allocate(1.bytes)
                one.writeByte(encoded.readByte())
                one.resetForRead()
                stream.append(one)
                assertEquals(
                    PeekOutcome.NeedsMoreData,
                    MqttPacketPubAckCodec.peekOutcome(stream),
                    "after ${i + 1} bytes",
                )
            }
            val last = BufferFactory.Default.allocate(1.bytes)
            last.writeByte(encoded.readByte())
            last.resetForRead()
            stream.append(last)
            assertEquals(PeekOutcome.Complete(totalBytes), MqttPacketPubAckCodec.peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    private fun encodeAndAssertBytes(
        msg: MqttPacket.PubAck,
        expected: ByteArray,
    ) {
        val buf = encode(msg)
        assertEquals(expected.size, buf.remaining(), "encoded byte count matches MQTT-3.1.1 §3.4 layout")
        val actual = buf.readByteArray(expected.size)
        assertContentEquals(expected, actual, "encoded bytes match MQTT-3.1.1 §3.4")
    }

    private fun bigEndianBufferOf(wire: ByteArray) =
        BufferFactory.Default
            .allocate(wire.size.bytes, ByteOrder.BIG_ENDIAN)
            .also { it.writeBytes(wire) }
            .also { it.resetForRead() }

    private fun encode(value: MqttPacket.PubAck): ReadBuffer =
        MqttPacketPubAckCodec.encode(value, EncodeContext.Empty, BufferFactory.Default)
}
