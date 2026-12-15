package com.ditchoom.buffer.codec.test.protocols.mqttv5

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.PeekOutcome
import com.ditchoom.buffer.codec.test.peekOutcome
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.payload.JpegImage
import com.ditchoom.buffer.codec.test.protocols.payload.JpegImageCodec
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Smoke test for the [MqttV5Packet] sealed
 * dispatcher. PINGREQ v5 is wire-bytewise identical to v3.1.1 PINGREQ
 * (`C0 00`); the value here is purely structural — proves the v5 sealed
 * parent + generated codec + peek path land cleanly.
 *
 * As of the parent is `<out P: Payload>`, so the dispatcher
 * is the generic class `MqttV5PacketCodec<P>(payloadCodec)`. Payload-free
 * variants are `: MqttV5Packet<Nothing>` — covariance makes them
 * assignable to any `MqttV5Packet<P>` instantiation, so tests for those
 * variants can pick any payload codec (we use [JpegImageCodec] by
 * convention).
 */
class MqttV5PingReqCodecTest {
    @Test
    fun encodesPingReqAsTwoBytes() {
        // §3.12.1 — PINGREQ wire is exactly C0 00.
        val msg = MqttV5Packet.PingReq()
        val buf = encode(msg)
        assertEquals(2, buf.remaining(), "encoded byte count matches §3.12.1 layout")
        val actual = buf.readByteArray(2)
        assertContentEquals(
            byteArrayOf(0xC0.toByte(), 0x00),
            actual,
            "encoded bytes match MQTT-5.0 §3.12 layout",
        )
    }

    @Test
    fun decodesPingReqFromSpecBytes() {
        val buf =
            BufferFactory.Default.allocate(2.bytes).also {
                it.writeByte(0xC0.toByte())
                it.writeByte(0x00)
            }
        buf.resetForRead()
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        val pingReq = assertIs<MqttV5Packet.PingReq>(decoded)
        assertEquals(MqttFixedHeader(0xC0u), pingReq.header)
    }

    @Test
    fun roundTripsPingReq() {
        val msg = MqttV5Packet.PingReq()
        val buf = encode(msg)
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        assertEquals(msg, decoded)
    }

    @Test
    fun peekFrameSizeForPingReqCompletesAtTwoBytes() {
        val pool = BufferPool()
        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            val two = BufferFactory.Default.allocate(2.bytes)
            two.writeByte(0xC0.toByte())
            two.writeByte(0x00)
            two.resetForRead()
            stream.append(two)
            assertEquals(PeekOutcome.Complete(2), jpegDispatcher().peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    @Test
    fun peekFrameSizeNeedsMoreDataDripFed() {
        // Header alone is insufficient — peek must read the var-int RL byte
        // before it can decide total frame length.
        val pool = BufferPool()
        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            assertEquals(PeekOutcome.NeedsMoreData, jpegDispatcher().peekOutcome(stream))

            val one = BufferFactory.Default.allocate(1.bytes)
            one.writeByte(0xC0.toByte())
            one.resetForRead()
            stream.append(one)
            assertEquals(
                PeekOutcome.NeedsMoreData,
                jpegDispatcher().peekOutcome(stream),
                "header alone — peek still needs the var-int byte",
            )

            val two = BufferFactory.Default.allocate(1.bytes)
            two.writeByte(0x00)
            two.resetForRead()
            stream.append(two)
            assertEquals(PeekOutcome.Complete(2), jpegDispatcher().peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun encode(value: MqttV5Packet<*>): ReadBuffer =
        jpegDispatcher().encode(value as MqttV5Packet<JpegImage>, EncodeContext.Empty, BufferFactory.Default)

    private fun jpegDispatcher(): MqttV5PacketCodec<JpegImage> = MqttV5PacketCodec(JpegImageCodec)
}
