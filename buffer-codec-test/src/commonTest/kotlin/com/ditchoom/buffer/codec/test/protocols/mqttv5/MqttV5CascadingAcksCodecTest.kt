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
import com.ditchoom.buffer.codec.test.protocols.mqttv5.authrc.V5AuthReasonCode
import com.ditchoom.buffer.codec.test.protocols.mqttv5.disconnectrc.V5DisconnectReasonCode
import com.ditchoom.buffer.codec.test.protocols.mqttv5.puback.V5PubAckReasonCode
import com.ditchoom.buffer.codec.test.protocols.mqttv5.unsuback.V5UnsubAckReasonCode
import com.ditchoom.buffer.codec.test.protocols.payload.JpegImage
import com.ditchoom.buffer.codec.test.protocols.payload.JpegImageCodec
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import com.ditchoom.buffer.writeBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Cascading-trailing-reason-code v5 acks. Drives
 * the new `@When("remaining >= 1")` grammar-2 predicate end-to-end. The
 * `[properties]` half of the cascade is deferred to + (lifting
 * the conditional inner shape to accept `@LengthPrefixed @UseCodec val:
 * List<E>?`).
 *
 * Each ack tested across both wire forms:
 *   - RL=2: `header + RL=2 + pid` — reasonCode null on decode, omit
 *     from wire on encode.
 *   - RL=3: `header + RL=3 + pid + rc` — reasonCode populated.
 *
 * DISCONNECT and AUTH have no packet identifier, so RL=0/RL=1
 * variants apply instead. Tested via the `Disconnect` /  `Auth`
 * branches.
 */
class MqttV5CascadingAcksCodecTest {
    @Test
    fun encodesPubAckWithoutReasonCodeAsTwoByteBody() {
        // §3.4.2.1 — Reason Code can be omitted when "Success and no
        // properties". Caller signals "omit" with reasonCode = null.
        val msg =
            MqttV5Packet.PubAck(
                packetIdentifier = 0x002Au,
                reasonCode = null,
            )
        val buf = encode(msg)
        assertContentEquals(
            byteArrayOf(0x40, 0x02, 0x00, 0x2A),
            buf.readByteArray(buf.remaining()),
        )
    }

    @Test
    fun encodesPubAckWithExplicitReasonCode() {
        val msg =
            MqttV5Packet.PubAck(
                packetIdentifier = 0x002Au,
                reasonCode = V5PubAckReasonCode.NoMatchingSubscribers(),
            )
        val buf = encode(msg)
        assertContentEquals(
            byteArrayOf(0x40, 0x03, 0x00, 0x2A, 0x10),
            buf.readByteArray(buf.remaining()),
        )
    }

    @Test
    fun decodesPubAckWithoutReasonCodeYieldsNull() {
        val wire = byteArrayOf(0x40, 0x02, 0x00, 0x2A)
        val buf =
            BufferFactory.Default
                .allocate(wire.size.bytes, ByteOrder.BIG_ENDIAN)
                .also {
                    it.writeBytes(wire)
                    it.resetForRead()
                }
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        val pubAck = assertIs<MqttV5Packet.PubAck>(decoded)
        assertEquals(0x002Au.toUShort(), pubAck.packetIdentifier)
        assertEquals(null, pubAck.reasonCode, "RL=2 leaves rc absent and reads back null")
    }

    @Test
    fun decodesPubAckWithExplicitReasonCode() {
        val wire = byteArrayOf(0x40, 0x03, 0x00, 0x2A, 0x10)
        val buf =
            BufferFactory.Default
                .allocate(wire.size.bytes, ByteOrder.BIG_ENDIAN)
                .also {
                    it.writeBytes(wire)
                    it.resetForRead()
                }
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        val pubAck = assertIs<MqttV5Packet.PubAck>(decoded)
        assertEquals(V5PubAckReasonCode.NoMatchingSubscribers(), pubAck.reasonCode)
    }

    @Test
    fun roundTripsPubAckBothCascadeForms() {
        val cases =
            listOf(
                MqttV5Packet.PubAck(packetIdentifier = 0x0001u, reasonCode = null),
                MqttV5Packet.PubAck(
                    packetIdentifier = 0x0001u,
                    reasonCode = V5PubAckReasonCode.ImplementationSpecificError(),
                ),
            )
        for (msg in cases) {
            val buf = encode(msg)
            val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
            assertEquals(msg, decoded, "round-trip $msg")
        }
    }

    @Test
    fun pubRecPubRelPubCompShareTheSameShape() {
        val pubRec =
            MqttV5Packet.PubRec(
                packetIdentifier = 0x0007u,
                reasonCode = V5PubAckReasonCode.UnspecifiedError(),
            )
        val pubRel =
            MqttV5Packet.PubRel(
                packetIdentifier = 0x0007u,
                reasonCode = V5PubAckReasonCode.PacketIdentifierNotFound(),
            )
        val pubComp =
            MqttV5Packet.PubComp(
                packetIdentifier = 0x0007u,
                reasonCode = V5PubAckReasonCode.PacketIdentifierNotFound(),
            )
        val unsubAck =
            MqttV5Packet.UnsubAck(
                packetIdentifier = 0x0007u,
                reasonCode = V5UnsubAckReasonCode.PacketIdentifierInUse(),
            )
        for (msg in listOf(pubRec, pubRel, pubComp, unsubAck)) {
            val buf = encode(msg)
            val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
            assertEquals(msg, decoded, "round-trip $msg")
        }
    }

    @Test
    fun encodesDisconnectWithoutReasonCodeAsTwoBytes() {
        // §3.14.2.1 — DISCONNECT can be the bare `E0 00` (Normal,
        // no properties).
        val msg = MqttV5Packet.Disconnect(reasonCode = null)
        val buf = encode(msg)
        assertContentEquals(byteArrayOf(0xE0.toByte(), 0x00), buf.readByteArray(buf.remaining()))
    }

    @Test
    fun encodesDisconnectWithExplicitReasonCode() {
        val msg =
            MqttV5Packet.Disconnect(
                reasonCode = V5DisconnectReasonCode.KeepAliveTimeout(),
            )
        val buf = encode(msg)
        assertContentEquals(
            byteArrayOf(0xE0.toByte(), 0x01, 0x8D.toByte()),
            buf.readByteArray(buf.remaining()),
        )
    }

    @Test
    fun roundTripsDisconnectBothCascadeForms() {
        val cases =
            listOf(
                MqttV5Packet.Disconnect(reasonCode = null),
                MqttV5Packet.Disconnect(reasonCode = V5DisconnectReasonCode.KeepAliveTimeout()),
            )
        for (msg in cases) {
            val buf = encode(msg)
            val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
            assertEquals(msg, decoded, "round-trip $msg")
        }
    }

    @Test
    fun roundTripsAuthBothCascadeForms() {
        val cases =
            listOf(
                MqttV5Packet.Auth(reasonCode = null),
                MqttV5Packet.Auth(reasonCode = V5AuthReasonCode.ContinueAuthentication()),
            )
        for (msg in cases) {
            val buf = encode(msg)
            val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
            assertEquals(msg, decoded, "round-trip $msg")
        }
    }

    @Test
    fun peekFrameSizeForPubAckCompletes() {
        // The bounding RL upstream gives the total frame width — peek
        // returns Complete(1 + vbi_width + rl).
        val msg =
            MqttV5Packet.PubAck(
                packetIdentifier = 0x0001u,
                reasonCode = V5PubAckReasonCode.NoMatchingSubscribers(),
            )
        val buf = encode(msg)
        val totalBytes = buf.remaining()

        val pool = BufferPool()
        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            stream.append(buf)
            assertEquals(PeekOutcome.Complete(totalBytes), jpegDispatcher().peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    @Test
    fun encodesPubAckWithEmptyPropertyBagAsRl4() {
        // §3.4.2.2.1 — RL=4 is the minimum that carries a Property
        // Length byte (0x00 = empty bag).
        val msg =
            MqttV5Packet.PubAck(
                packetIdentifier = 0x002Au,
                reasonCode = V5PubAckReasonCode.NoMatchingSubscribers(),
                properties = V5PropertyBag.EMPTY,
            )
        val buf = encode(msg)
        assertContentEquals(
            byteArrayOf(0x40, 0x04, 0x00, 0x2A, 0x10, 0x00),
            buf.readByteArray(buf.remaining()),
        )
    }

    @Test
    fun encodesPubAckWithPopulatedPropertyBag() {
        // RL = 2 (pid) + 1 (rc) + 1 (propLen) + 5 (MessageExpiry) = 9
        val msg =
            MqttV5Packet.PubAck(
                packetIdentifier = 0x002Au,
                reasonCode = V5PubAckReasonCode.Success(),
                properties = V5PropertyBag.of(MqttV5Property.MessageExpiryInterval(seconds = 60u)),
            )
        val buf = encode(msg)
        assertContentEquals(
            byteArrayOf(
                0x40,
                0x09, // RL = 9
                0x00,
                0x2A, // pid = 42
                0x00, // rc = Success
                0x05, // propLen = 5
                0x02, // MessageExpiryInterval id
                0x00,
                0x00,
                0x00,
                0x3C, // expiry = 60
            ),
            buf.readByteArray(buf.remaining()),
        )
    }

    @Test
    fun roundTripsPubAckAllFourCascadeForms() {
        val cases =
            listOf(
                // Form 1: bare PUBACK, no rc, no props
                MqttV5Packet.PubAck(packetIdentifier = 0x0001u),
                // Form 2: rc only (RL<4 elides propLen)
                MqttV5Packet.PubAck(
                    packetIdentifier = 0x0001u,
                    reasonCode = V5PubAckReasonCode.NoMatchingSubscribers(),
                ),
                // Form 3: rc + empty property bag (RL=4)
                MqttV5Packet.PubAck(
                    packetIdentifier = 0x0001u,
                    reasonCode = V5PubAckReasonCode.Success(),
                    properties = V5PropertyBag.EMPTY,
                ),
                // Form 4: rc + non-empty property bag
                MqttV5Packet.PubAck(
                    packetIdentifier = 0x0001u,
                    reasonCode = V5PubAckReasonCode.Success(),
                    properties =
                        V5PropertyBag.of(
                            MqttV5Property.MessageExpiryInterval(seconds = 3_600u),
                            MqttV5Property.ContentType(value = "text/plain"),
                        ),
                ),
            )
        for (msg in cases) {
            val buf = encode(msg)
            val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
            assertEquals(msg, decoded, "round-trip $msg")
        }
    }

    @Test
    fun roundTripsDisconnectWithProperties() {
        // body = 1 (rc) + 1 (propLen=5) + 5 (MessageExpiry) = 7
        val original =
            MqttV5Packet.Disconnect(
                // Normal disconnection (with reason for properties to attach)
                reasonCode = V5DisconnectReasonCode.NormalDisconnection(),
                properties = V5PropertyBag.of(MqttV5Property.MessageExpiryInterval(seconds = 60u)),
            )
        val buf = encode(original)
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        assertEquals(original, decoded)
    }

    @Test
    fun peekFrameSizeForDisconnectDripFed() {
        val msg = MqttV5Packet.Disconnect(reasonCode = V5DisconnectReasonCode.KeepAliveTimeout())
        val buf = encode(msg)
        val totalBytes = buf.remaining()

        val pool = BufferPool()
        val stream = StreamProcessor.create(pool, ByteOrder.BIG_ENDIAN)
        try {
            assertEquals(PeekOutcome.NeedsMoreData, jpegDispatcher().peekOutcome(stream))
            // Drip-feed each byte; only the final byte makes the bounded RL
            // peek complete.
            for (i in 0 until totalBytes - 1) {
                val one = BufferFactory.Default.allocate(1.bytes)
                one.writeByte(buf.readByte())
                one.resetForRead()
                stream.append(one)
                assertEquals(
                    PeekOutcome.NeedsMoreData,
                    jpegDispatcher().peekOutcome(stream),
                    "after ${i + 1} bytes",
                )
            }
            val last = BufferFactory.Default.allocate(1.bytes)
            last.writeByte(buf.readByte())
            last.resetForRead()
            stream.append(last)
            assertEquals(PeekOutcome.Complete(totalBytes), jpegDispatcher().peekOutcome(stream))
        } finally {
            stream.release()
            pool.trim()
        }
    }

    @Test
    fun pubRecRoundTripsWithPropertyBag() {
        // Tier A — PUBREC now carries the optional
        // trailing property bag ( cascade shape extended to PUBREC).
        // Wire layout: 50 RL pid rc propLen <props...>
        val msg =
            MqttV5Packet.PubRec(
                packetIdentifier = 0x0099u,
                reasonCode = V5PubAckReasonCode.UnspecifiedError(),
                properties = V5PropertyBag.of(MqttV5Property.ReasonString(value = "rate")),
            )
        val buf = encode(msg)
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        assertEquals(msg, decoded)
    }

    @Test
    fun pubRelRoundTripsWithPropertyBag() {
        val msg =
            MqttV5Packet.PubRel(
                packetIdentifier = 0x00ABu,
                reasonCode = V5PubAckReasonCode.PacketIdentifierNotFound(),
                properties = V5PropertyBag.of(MqttV5Property.ReasonString(value = "miss")),
            )
        val buf = encode(msg)
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        assertEquals(msg, decoded)
    }

    @Test
    fun pubCompRoundTripsWithPropertyBag() {
        val msg =
            MqttV5Packet.PubComp(
                packetIdentifier = 0x00CDu,
                reasonCode = V5PubAckReasonCode.Success(),
                properties = V5PropertyBag.EMPTY,
            )
        val buf = encode(msg)
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        assertEquals(msg, decoded)
    }

    @Test
    fun unsubAckRoundTripsWithPropertyBag() {
        val msg =
            MqttV5Packet.UnsubAck(
                packetIdentifier = 0x00EFu,
                reasonCode = V5UnsubAckReasonCode.NoSubscriptionExisted(),
                properties = V5PropertyBag.of(MqttV5Property.ReasonString(value = "no match")),
            )
        val buf = encode(msg)
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        assertEquals(msg, decoded)
    }

    @Test
    fun authRoundTripsWithPropertyBag() {
        // AUTH carries the authentication-method/data exchange in its
        // property bag. AuthenticationMethod (0x15) is now representable;
        // Authentication Data (0x16, binary @Payload) remains deferred to
        // Tier C (multi-payload dispatcher).
        val msg =
            MqttV5Packet.Auth(
                reasonCode = V5AuthReasonCode.ContinueAuthentication(),
                properties = V5PropertyBag.of(MqttV5Property.AuthenticationMethod(value = "SCRAM-SHA-256")),
            )
        val buf = encode(msg)
        val decoded = jpegDispatcher().decode(buf, DecodeContext.Empty)
        assertEquals(msg, decoded)
    }

    @Test
    fun pubRecRejectsPropertiesWithoutReasonCode() {
        assertFailsWith<IllegalArgumentException> {
            MqttV5Packet.PubRec(
                packetIdentifier = 0x0099u,
                reasonCode = null,
                properties = V5PropertyBag.EMPTY,
            )
        }
    }

    @Test
    fun pubRelRejectsPropertiesWithoutReasonCode() {
        assertFailsWith<IllegalArgumentException> {
            MqttV5Packet.PubRel(
                packetIdentifier = 0x0099u,
                reasonCode = null,
                properties = V5PropertyBag.EMPTY,
            )
        }
    }

    @Test
    fun pubCompRejectsPropertiesWithoutReasonCode() {
        assertFailsWith<IllegalArgumentException> {
            MqttV5Packet.PubComp(
                packetIdentifier = 0x0099u,
                reasonCode = null,
                properties = V5PropertyBag.EMPTY,
            )
        }
    }

    @Test
    fun unsubAckRejectsPropertiesWithoutReasonCode() {
        assertFailsWith<IllegalArgumentException> {
            MqttV5Packet.UnsubAck(
                packetIdentifier = 0x0099u,
                reasonCode = null,
                properties = V5PropertyBag.EMPTY,
            )
        }
    }

    @Test
    fun authRejectsPropertiesWithoutReasonCode() {
        assertFailsWith<IllegalArgumentException> {
            MqttV5Packet.Auth(
                reasonCode = null,
                properties = V5PropertyBag.EMPTY,
            )
        }
    }

    @Test
    fun pubAckRejectsPropertiesWithoutReasonCode() {
        // Caller cannot construct `(rc=null,
        // properties=non-null)` because the wire would misframe (the
        // propLen byte would land where rc should be on decode).
        // The init-block require fires immediately at construction.
        val ex =
            assertFailsWith<IllegalArgumentException> {
                MqttV5Packet.PubAck(
                    packetIdentifier = 0x002Au,
                    reasonCode = null,
                    properties = V5PropertyBag.EMPTY,
                )
            }
        assertEquals(
            true,
            ex.message?.contains("cascade invariant"),
            "expected cascade-invariant message, got: ${ex.message}",
        )
    }

    @Test
    fun pubAckRejectsNonEmptyPropertiesWithoutReasonCode() {
        assertFailsWith<IllegalArgumentException> {
            MqttV5Packet.PubAck(
                packetIdentifier = 0x002Au,
                reasonCode = null,
                properties = V5PropertyBag.of(MqttV5Property.MessageExpiryInterval(seconds = 60u)),
            )
        }
    }

    @Test
    fun disconnectRejectsPropertiesWithoutReasonCode() {
        val ex =
            assertFailsWith<IllegalArgumentException> {
                MqttV5Packet.Disconnect(
                    reasonCode = null,
                    properties = V5PropertyBag.EMPTY,
                )
            }
        assertEquals(
            true,
            ex.message?.contains("cascade invariant"),
            "expected cascade-invariant message, got: ${ex.message}",
        )
    }

    @Test
    fun disconnectRejectsNonEmptyPropertiesWithoutReasonCode() {
        assertFailsWith<IllegalArgumentException> {
            MqttV5Packet.Disconnect(
                reasonCode = null,
                properties = V5PropertyBag.of(MqttV5Property.ContentType(value = "application/json")),
            )
        }
    }

    // The *RejectsInvalidReasonCode tests
    // that exercised the per-packet UByte allowlists are deleted: the typed
    // V5{PubAck,UnsubAck,Disconnect,Auth,Connect}ReasonCode sealed parents
    // make the bogus-byte construction (e.g. `reasonCode = 0xFFu`) a
    // compile-time error rather than a runtime require failure. The
    // *RejectsPropertiesWithoutReasonCode tests stay — those exercise
    // the cascade invariant (orthogonal to typing).

    @Suppress("UNCHECKED_CAST")
    private fun encode(value: MqttV5Packet<*>): ReadBuffer =
        jpegDispatcher().encode(value as MqttV5Packet<JpegImage>, EncodeContext.Empty, BufferFactory.Default)

    private fun jpegDispatcher(): MqttV5PacketCodec<JpegImage> = MqttV5PacketCodec(JpegImageCodec)
}
