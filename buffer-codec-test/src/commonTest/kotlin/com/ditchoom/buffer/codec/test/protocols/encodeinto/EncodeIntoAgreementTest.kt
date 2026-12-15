package com.ditchoom.buffer.codec.test.protocols.encodeinto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.LengthPrefixOverflowException
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.asReadBuffer
import com.ditchoom.buffer.codec.test.protocols.forwardcompat.ForwardCompatibleOp
import com.ditchoom.buffer.codec.test.protocols.forwardcompat.ForwardCompatibleOpCodec
import com.ditchoom.buffer.codec.test.protocols.forwardcompat.OpCode
import com.ditchoom.buffer.codec.test.protocols.http3fc.Http3FcFrame
import com.ditchoom.buffer.codec.test.protocols.http3fc.Http3FcFrameCodec
import com.ditchoom.buffer.codec.test.protocols.http3fc.Http3FcSetting
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttConnectFlags
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacket
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacketCodec
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttTopicFilter
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttUnsubscribeTopic
import com.ditchoom.buffer.codec.test.protocols.mqtt.suback.MqttV3SubAckReturnCode
import com.ditchoom.buffer.codec.test.protocols.mqttv5.MqttV5Packet
import com.ditchoom.buffer.codec.test.protocols.mqttv5.MqttV5PacketCodec
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryData
import com.ditchoom.buffer.codec.test.protocols.payload.PacketId
import com.ditchoom.buffer.codec.test.protocols.slice14b.Slice14bFramedFrameFixed
import com.ditchoom.buffer.codec.test.protocols.slice14b.Slice14bFramedFrameFixedCodec
import com.ditchoom.buffer.codec.test.protocols.slice14b.Slice14bFramedFrameVariable
import com.ditchoom.buffer.codec.test.protocols.slice14b.Slice14bFramedFrameVariableCodec
import com.ditchoom.buffer.codec.test.protocols.slice14c.Slice14cFramedDispatch
import com.ditchoom.buffer.codec.test.protocols.slice14c.Slice14cFramedDispatchCodec
import com.ditchoom.buffer.codec.test.protocols.slice14c.Slice14cTinyHeader
import com.ditchoom.buffer.copyToByteArray
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.readBytes
import com.ditchoom.buffer.writeText
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/** A payload of raw bytes; [codec] decides whether its size is reported up front. */
class Blob(
    val bytes: ReadBuffer,
) : Payload

/** Reports [WireSize.exact]: the frame is written straight into the caller's buffer. */
object ExactBlobCodec : Codec<Blob> {
    override val wireSize: WireSize = WireSize.atLeast(0.bytes) // phase 4

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Blob = Blob(buffer.readBytes(buffer.remaining()))

    override fun encode(
        buffer: WriteBuffer,
        value: Blob,
        context: EncodeContext,
    ) {
        buffer.write(value.bytes, value.bytes.position(), value.bytes.remaining())
    }

    override fun wireSize(
        value: Blob,
        context: EncodeContext,
    ): WireSize = WireSize.exact(value.bytes.remaining().bytes)
}

/** Reports [WireSize.atLeast(0.bytes)]: the part is staged through a chain. Records where it was encoded. */
object UnsizedBlobCodec : Codec<Blob> {
    override val wireSize: WireSize = WireSize.atLeast(0.bytes) // phase 4

    var encodedInto: List<String> = emptyList()

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Blob = ExactBlobCodec.decode(buffer, context)

    override fun encode(
        buffer: WriteBuffer,
        value: Blob,
        context: EncodeContext,
    ) {
        encodedInto = encodedInto + (buffer::class.simpleName ?: "?")
        ExactBlobCodec.encode(buffer, value, context)
    }
}

/**
 * Every generated `@FramedBy` codec's size-first `encodeInto` writes the bytes its allocating
 * `encode` hands back — and, for MQTT, the bytes a hand-written encoder writes — across the
 * remaining-length width edges (127/128, 16383/16384, 2097151/2097152), strings whose UTF-8 length
 * crosses them in 1-, 2-, 3- and 4-byte characters, the Short prefix's 65535 limit, and into
 * exact-capacity, offset, and chained destinations.
 */
class EncodeIntoAgreementTest {
    private val heap = BufferFactory.managed()
    private val exactMqtt = MqttPacketCodec(ExactBlobCodec)
    private val unsizedMqtt = MqttPacketCodec(UnsizedBlobCodec)

    private fun blob(size: Int): Blob {
        val b = heap.allocate(size.bytes)
        for (i in 0 until size) b.writeByte((i * 31 + 7).toByte())
        b.resetForRead()
        return Blob(b)
    }

    private fun ReadBuffer.bytes(): ByteArray = copyToByteArray(remaining())

    /** Which destination shapes [assertIntoMatches] writes into. */
    private enum class Destinations {
        /** Exact capacity, at an offset twice, a chain, and one byte short. */
        Every,

        /** Exact capacity and one byte short: a multi-MiB body, kept inside the JS test timeout. */
        ExactAndShort,
    }

    /** Writes [write] into each destination shape and checks each against [expected]. */
    private fun assertIntoMatches(
        expected: ByteArray,
        label: String,
        destinations: Destinations = Destinations.Every,
        write: (WriteBuffer) -> Unit,
    ) {
        // Exact capacity: no slack is needed.
        val exact = heap.allocate(expected.size.bytes)
        write(exact)
        assertEquals(expected.size, exact.position(), "$label: position after encodeInto")
        exact.resetForRead()
        assertContentEquals(expected, exact.bytes(), "$label: exact-capacity bytes")
        if (destinations == Destinations.Every) assertOffsetAndChainMatch(expected, label, write)

        // One byte short: the frame does not fit.
        if (expected.isNotEmpty()) {
            assertFailsWith<BufferOverflowException>("$label: one byte short") { write(heap.allocate((expected.size - 1).bytes)) }
        }
    }

    private fun assertOffsetAndChainMatch(
        expected: ByteArray,
        label: String,
        write: (WriteBuffer) -> Unit,
    ) {
        // At an offset, twice in a row: the frame starts at position() and leaves it past the end.
        val offset = heap.allocate((3 + 2 * expected.size).bytes)
        offset.writeByte(1)
        offset.writeByte(2)
        offset.writeByte(3)
        write(offset)
        write(offset)
        offset.resetForRead()
        offset.position(3)
        assertContentEquals(expected + expected, offset.bytes(), "$label: back-to-back at an offset")

        // Into a chain: encodeInto takes any WriteBuffer. Small links put boundaries inside every
        // part; capped at ~64 links so a multi-MiB body stays cheap on the JS runtimes.
        val pool = BufferPool(defaultBufferSize = maxOf(CHAIN_LINK_BYTES, expected.size / CHAIN_MAX_LINKS).bytes)
        val chain = ChainedWriteBuffer(pool)
        try {
            write(chain)
            val sealed = (chain.seal() as ChainSeal.Fits).segments
            val out = heap.allocate(expected.size.bytes)
            try {
                sealed.forEachRun { out.write(it) }
            } finally {
                sealed.close()
            }
            out.resetForRead()
            assertContentEquals(expected, out.bytes(), "$label: chained destination")
        } finally {
            chain.release()
        }
    }

    private fun mqttAgrees(
        packet: MqttPacket<Blob>,
        context: EncodeContext = EncodeContext.Empty,
        label: String = packet.toString().take(60),
        destinations: Destinations = Destinations.Every,
    ) {
        val expected = exactMqtt.encode(packet, context, heap).bytes()
        HandMqtt.encode(packet, context)?.let { assertContentEquals(it, expected, "$label: hand vs old encode") }
        assertIntoMatches(expected, "$label (exact payload codec)", destinations) { exactMqtt.encodeInto(it, packet, context) }
        assertIntoMatches(expected, "$label (unsized payload codec)", destinations) { unsizedMqtt.encodeInto(it, packet, context) }
    }

    @Test
    fun everyMqttPacketAgrees() {
        val connect =
            MqttPacket.Connect(
                protocolName = "MQTT",
                protocolLevel = 4u,
                connectFlags = MqttConnectFlags(0x02u),
                keepAliveSeconds = 60u,
                clientId = "client-1",
            )
        mqttAgrees(connect)
        mqttAgrees(
            MqttPacket.Connect(
                protocolName = "MQTT",
                protocolLevel = 4u,
                connectFlags = MqttConnectFlags(0xC6u),
                keepAliveSeconds = 30u,
                clientId = "c",
                willTopic = "will/トピック",
                willPayload = BinaryData(byteArrayOf(1, 2, 3)),
                username = "user😀",
                password = BinaryData(byteArrayOf(9, 8, 7, 6)),
            ),
        )
        mqttAgrees(MqttPacket.ConnAck(connectAckFlags = 1u, returnCode = 0u))
        mqttAgrees(MqttPacket.Publish(topic = "a/b", payload = blob(16)))
        mqttAgrees(MqttPacket.Publish(MqttFixedHeader(0x32u), "a/b", PacketId(7u), blob(1024)))
        mqttAgrees(MqttPacket.Publish(topic = "", payload = blob(0)))
        mqttAgrees(MqttPacket.PubAck(packetIdentifier = 0xBEEFu))
        mqttAgrees(MqttPacket.PubRec(packetIdentifier = 1u))
        mqttAgrees(MqttPacket.PubRel(packetIdentifier = 2u))
        mqttAgrees(MqttPacket.PubComp(packetIdentifier = 3u))
        mqttAgrees(
            MqttPacket.Subscribe(
                packetIdentifier = 10u,
                topicFilters = listOf(MqttTopicFilter("a/#", 1u), MqttTopicFilter("b/+/c", 0u)),
            ),
        )
        mqttAgrees(
            MqttPacket.SubAck(
                packetIdentifier = 10u,
                returnCodes = listOf(MqttV3SubAckReturnCode.SuccessMaximumQoS1, MqttV3SubAckReturnCode.Failure),
            ),
        )
        mqttAgrees(MqttPacket.Unsubscribe(packetIdentifier = 11u, topics = listOf(MqttUnsubscribeTopic("x/y"))))
        mqttAgrees(MqttPacket.UnsubAck(packetIdentifier = 11u))
        mqttAgrees(MqttPacket.PingReq())
        mqttAgrees(MqttPacket.PingResp())
        mqttAgrees(MqttPacket.Disconnect())
    }

    @Test
    fun remainingLengthWidthEdgesAgree() {
        // Body = 2 (topic prefix) + 1 (topic) + payload: each edge of the 1..4-byte varint.
        for (body in intArrayOf(3, 127, 128, 16_383, 16_384)) {
            mqttAgrees(MqttPacket.Publish(topic = "t", payload = blob(body - 3)), label = "body=$body")
        }
    }

    @Test
    fun fourByteRemainingLengthEdgeAgrees() {
        // The 3-to-4-byte varint edge needs a 2 MiB body; its own test, so it has its own time budget.
        for (body in intArrayOf(2_097_151, 2_097_152)) {
            val packet = MqttPacket.Publish(topic = "t", payload = blob(body - 3))
            mqttAgrees(packet, label = "body=$body", destinations = Destinations.ExactAndShort)
        }
    }

    @Test
    fun textWhoseUtf8LengthCrossesAWidthEdgeAgrees() {
        // 1-, 2-, 3- and 4-byte UTF-8 (the last a surrogate pair): walk the topic across the
        // 127/128 body edge, and across 16383/16384 with a payload filling the rest.
        for (unit in listOf("a", "é", "中", "😀")) {
            val unitBytes = unit.encodeToByteArray().size
            for (count in 0..(140 / unitBytes)) {
                val topic = unit.repeat(count)
                mqttAgrees(MqttPacket.Publish(topic = topic, payload = blob(0)), label = "$unit x$count")
            }
            for (delta in -2..2) {
                val topic = unit.repeat(40)
                val filler = 16_384 + delta - 2 - topic.encodeToByteArray().size
                mqttAgrees(MqttPacket.Publish(topic = topic, payload = blob(filler)), label = "$unit 16384$delta")
            }
        }
    }

    @Test
    fun shortPrefixLimitAgreesAndOverflowIsTyped() {
        val atLimit = "x".repeat(65_535)
        mqttAgrees(MqttPacket.Publish(topic = atLimit, payload = blob(1)), label = "topic at 65535")
        val over = MqttPacket.Publish(topic = "😀".repeat(16_384), payload = blob(1))
        assertFailsWith<EncodeException> { exactMqtt.encode(over, EncodeContext.Empty, heap) }
        val e =
            assertFailsWith<LengthPrefixOverflowException> {
                exactMqtt.encodeInto(heap.allocate(70_000.bytes), over, EncodeContext.Empty)
            }
        assertEquals(65_536.bytes, e.byteCount)
        assertEquals(65_535L.bytes, e.maxBytes)
    }

    @Test
    fun loneSurrogateIsRefusedOnBothPaths() {
        val packet = MqttPacket.Publish(topic = "a" + Char(0xD800) + "b", payload = blob(2))
        // Strict, fixed at compile time, rejects it on both paths.
        assertFailsWith<MalformedTextException> { exactMqtt.encode(packet, EncodeContext.Empty, heap) }
        assertFailsWith<MalformedTextException> { exactMqtt.encodeInto(heap.allocate(64.bytes), packet, EncodeContext.Empty) }
    }

    @Test
    fun anUnsizedPartIsStagedThroughAChain() {
        UnsizedBlobCodec.encodedInto = emptyList()
        unsizedMqtt.encodeInto(heap.allocate(64.bytes), MqttPacket.Publish(topic = "t", payload = blob(5)), EncodeContext.Empty)
        assertEquals(listOf("ChainedWriteBuffer"), UnsizedBlobCodec.encodedInto)
        UnsizedBlobCodec.encodedInto = emptyList()
        exactMqtt.encodeInto(heap.allocate(64.bytes), MqttPacket.Publish(topic = "t", payload = blob(5)), EncodeContext.Empty)
        assertEquals(emptyList(), UnsizedBlobCodec.encodedInto)
    }

    @Test
    fun aStagedPartKeepsTheCallersByteOrder() {
        // A Default-order field staged through a chain must land in the destination's order.
        val packet = MqttPacket.Publish(MqttFixedHeader(0x32u), "t", PacketId(0x0102u), blob(3))
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val direct = heap.allocate(32.bytes, order)
            exactMqtt.encodeInto(direct, packet, EncodeContext.Empty)
            val staged = heap.allocate(32.bytes, order)
            unsizedMqtt.encodeInto(staged, packet, EncodeContext.Empty)
            direct.resetForRead()
            staged.resetForRead()
            assertContentEquals(direct.bytes(), staged.bytes(), "order=$order")
        }
    }

    @Test
    fun aLittleEndianDestinationKeepsBigEndianPrefixesAndRoundTrips() {
        // Length prefixes are big-endian on the wire whatever the buffer's order; decode reads them
        // back from the same little-endian buffer.
        val topic = "温度/😀".repeat(20)
        val topicBytes = topic.encodeToByteArray().size
        val packets =
            listOf(
                MqttPacket.Publish(MqttFixedHeader(0x32u), topic, PacketId(0x0102u), blob(300)),
                MqttPacket.Connect(
                    protocolName = "MQTT",
                    protocolLevel = 4u,
                    connectFlags = MqttConnectFlags(0xC6u),
                    keepAliveSeconds = 0x1234u,
                    clientId = "c",
                    willTopic = "w",
                    willPayload = BinaryData(byteArrayOf(1, 2)),
                    username = "u",
                    password = BinaryData(byteArrayOf(3)),
                ),
            )
        for (packet in packets) {
            val out = heap.allocate(1024.bytes, ByteOrder.LITTLE_ENDIAN)
            exactMqtt.encodeInto(out, packet, EncodeContext.Empty)
            out.resetForRead()
            if (packet is MqttPacket.Publish) {
                // header, 3-byte remaining length (body > 16383? no: 2 bytes), then the topic prefix.
                val wire = out.peek()
                val prefixAt = 1 + (if (wire[1].toInt() and 0x80 != 0) 2 else 1)
                assertEquals(topicBytes, ((wire[prefixAt].toInt() and 0xFF) shl 8) or (wire[prefixAt + 1].toInt() and 0xFF))
            }
            val decoded = exactMqtt.decode(out, com.ditchoom.buffer.codec.DecodeContext.Empty)
            // Payload handles print an identity hash; compare everything else.
            val identity = Regex("@-?[0-9a-fA-F]+")
            assertEquals(
                packet.toString().substringBefore("payload=").replace(identity, ""),
                decoded.toString().substringBefore("payload=").replace(identity, ""),
            )
        }
    }

    @Test
    fun mqttV5PacketsAgree() {
        val codec = MqttV5PacketCodec(ExactBlobCodec)
        val packets =
            listOf<MqttV5Packet<Blob>>(
                MqttV5Packet.Publish(topic = "v5/topic", payload = blob(10)),
                MqttV5Packet.Publish(MqttFixedHeader(0x32u), "v5/中", PacketId(3u), payload = blob(200)),
                MqttV5Packet.Connect(
                    protocolName = "MQTT",
                    protocolLevel = 5u,
                    connectFlags = MqttConnectFlags(0x02u),
                    keepAliveSeconds = 10u,
                    clientId = "v5",
                ),
            )
        for (p in packets) {
            val expected = codec.encode(p, EncodeContext.Empty, heap).bytes()
            assertIntoMatches(expected, p.toString().take(40)) { codec.encodeInto(it, p, EncodeContext.Empty) }
        }
    }

    @Test
    fun otherFramedCodecsAgree() {
        val ctx = EncodeContext.Empty

        fun check(
            label: String,
            old: ReadBuffer,
            into: (WriteBuffer) -> Unit,
        ) = assertIntoMatches(old.bytes(), label, write = into)

        val fixed = Slice14bFramedFrameFixed(payload = 7u, tail = 0x1234u)
        check("14b fixed", Slice14bFramedFrameFixedCodec.encode(fixed, ctx, heap)) {
            Slice14bFramedFrameFixedCodec.encodeInto(it, fixed, ctx)
        }
        for (message in listOf("", "hi", "é".repeat(70), "x".repeat(200))) {
            val variable = Slice14bFramedFrameVariable(message)
            check("14b variable ${message.length}", Slice14bFramedFrameVariableCodec.encode(variable, ctx, heap)) {
                Slice14bFramedFrameVariableCodec.encodeInto(it, variable, ctx)
            }
        }
        val dispatch =
            listOf(
                Slice14cFramedDispatch.A(Slice14cTinyHeader(0x10u), 1u, 2u),
                Slice14cFramedDispatch.B(Slice14cTinyHeader(0x20u), "message"),
            )
        for (d in dispatch) {
            check("14c $d", Slice14cFramedDispatchCodec.encode(d, ctx, heap)) { Slice14cFramedDispatchCodec.encodeInto(it, d, ctx) }
        }
        val unknownRaw =
            heap
                .allocate(3.bytes)
                .also { it.writeByte(9) }
                .also { it.writeByte(8) }
                .also { it.writeByte(7) }
        unknownRaw.resetForRead()
        val ops =
            listOf(
                ForwardCompatibleOp.Scroll(OpCode(0x12u), -5),
                ForwardCompatibleOp.SetTitle(OpCode(0x34u), "title"),
                ForwardCompatibleOp.Unknown(0x77, unknownRaw),
            )
        for (op in ops) {
            check("fc $op", ForwardCompatibleOpCodec.encode(op, ctx, heap)) { ForwardCompatibleOpCodec.encodeInto(it, op, ctx) }
        }
        assertEquals(3, unknownRaw.remaining(), "the preserved payload is copied, not consumed")
        val raw = { n: Int -> heap.allocate(n.bytes).also { b -> repeat(n) { b.writeByte(it.toByte()) } }.also { it.resetForRead() } }
        val frames =
            listOf(
                Http3FcFrame.Data(payload = raw(5)),
                Http3FcFrame.Data(payload = raw(70)),
                Http3FcFrame.Settings(entries = listOf(Http3FcSetting(1uL, 100uL), Http3FcSetting(0x4000uL, 1uL))),
                Http3FcFrame.PushPromise(pushId = 16_384uL, encodedFieldSection = raw(3)),
                Http3FcFrame.GoAway(id = 63uL),
                Http3FcFrame.GoAway(id = 1uL shl 40),
                Http3FcFrame.Extension(payload = raw(0)),
                Http3FcFrame.Unknown(0x21uL, raw(4)),
                Http3FcFrame.Unknown(0x1f_ffffuL, raw(2)),
            )
        for (f in frames) {
            check("h3 $f", Http3FcFrameCodec.encode(f, ctx, heap)) { Http3FcFrameCodec.encodeInto(it, f, ctx) }
        }
    }

    @Test
    fun aPartWhoseSizeLiesIsReportedTyped() {
        val liar =
            object : Codec<Blob> {
                override val wireSize: WireSize = WireSize.atLeast(0.bytes) // phase 4

                override fun decode(
                    buffer: ReadBuffer,
                    context: DecodeContext,
                ): Blob = ExactBlobCodec.decode(buffer, context)

                override fun encode(
                    buffer: WriteBuffer,
                    value: Blob,
                    context: EncodeContext,
                ) = ExactBlobCodec.encode(buffer, value, context)

                override fun wireSize(
                    value: Blob,
                    context: EncodeContext,
                ): WireSize = WireSize.exact((value.bytes.remaining() + 1).bytes)
            }
        val e =
            assertFailsWith<com.ditchoom.buffer.codec.EncodedSizeMismatchException> {
                MqttPacketCodec(
                    liar,
                ).encodeInto(heap.allocate(64.bytes), MqttPacket.Publish(topic = "t", payload = blob(4)), EncodeContext.Empty)
            }
        assertEquals(e.declaredBytes, e.writtenBytes + 1.bytes)
        assertIs<EncodeException>(e)
    }
}

/** The remaining bytes, leaving the position where it was. */
private fun ReadBuffer.peek(): ByteArray {
    val at = position()
    return copyToByteArray(remaining()).also { position(at) }
}

/** An independent MQTT 3.1.1 writer, for the agreement's third leg. */
private object HandMqtt {
    fun encode(
        p: MqttPacket<Blob>,
        context: EncodeContext,
    ): ByteArray? {
        val policy = Utf8.Strict
        val body = mutableListOf<Byte>()

        fun short(v: Int) {
            body += (v ushr 8).toByte()
            body += v.toByte()
        }

        fun text(s: String) {
            val b = BufferFactory.managed().allocate((policy.size(s) + 1).bytes)
            b.writeText(s, policy)
            b.resetForRead()
            short(b.remaining())
            body += b.copyToByteArray(b.remaining()).toList()
        }
        val header: Int
        when (p) {
            is MqttPacket.Publish -> {
                header = p.header.raw.toInt()
                text(p.topic)
                p.packetId?.let { short(it.raw.toInt()) }
                body +=
                    p.payload.bytes
                        .peek()
                        .toList()
            }
            is MqttPacket.PubAck -> {
                header = p.header.raw.toInt()
                short(p.packetIdentifier.toInt())
            }
            is MqttPacket.Connect -> {
                header = p.header.raw.toInt()
                text(p.protocolName)
                body += p.protocolLevel.toByte()
                body += p.connectFlags.raw.toByte()
                short(p.keepAliveSeconds.toInt())
                text(p.clientId)
                if (p.connectFlags.willPresent) {
                    text(p.willTopic!!)
                    val w = p.willPayload!!.data.asReadBuffer()
                    short(w.remaining())
                    body += w.peek().toList()
                }
                if (p.connectFlags.usernamePresent) text(p.username!!)
                if (p.connectFlags.passwordPresent) {
                    val w = p.password!!.data.asReadBuffer()
                    short(w.remaining())
                    body += w.peek().toList()
                }
            }
            else -> return null
        }
        val out = mutableListOf(header.toByte())
        var v = body.size
        do {
            var e = v and 0x7F
            v = v ushr 7
            if (v > 0) e = e or 0x80
            out += e.toByte()
        } while (v > 0)
        return (out + body).toByteArray()
    }
}

private const val CHAIN_LINK_BYTES = 64

private const val CHAIN_MAX_LINKS = 64
