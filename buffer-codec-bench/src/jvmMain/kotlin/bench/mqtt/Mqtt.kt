package bench.mqtt

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.BufferFactoryKey
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.asReadBuffer
import com.ditchoom.buffer.codec.byteSize
import com.ditchoom.buffer.codec.ownedBytesFrom
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttConnectFlags
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacket
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryData
import com.ditchoom.buffer.codec.test.protocols.payload.PacketId
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.utf8Size
import com.ditchoom.buffer.writeText

/** Zero-copy PUBLISH payload: a slice of the input buffer (no bytes move). */
@JvmInline
value class SlicePayload(
    val bytes: ReadBuffer,
) : Payload

object SlicePayloadCodec : Codec<SlicePayload> {
    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): SlicePayload = SlicePayload(buffer.readBytes(buffer.remaining()))

    override fun encode(
        buffer: WriteBuffer,
        value: SlicePayload,
        context: EncodeContext,
    ) {
        val b = value.bytes
        val p = b.position()
        buffer.write(b)
        b.position(p)
    }

    override fun wireSize(
        value: SlicePayload,
        context: EncodeContext,
    ): WireSize = WireSize.Exact(value.bytes.remaining())

    override fun peekFrameSize(
        stream: StreamProcessor,
        baseOffset: Int,
    ): PeekResult = PeekResult.NoFraming
}

/** Every approach copies CONNECT's binary fields (will payload, password) into heap memory. */
val HEAP: BufferFactory = BufferFactory.managed()
val DECODE_CTX: DecodeContext = DecodeContext.Empty.with(BufferFactoryKey, HEAP)

/**
 * The floor: a careful hand-written MQTT 3.1.1 reader/writer over the same [ReadBuffer], producing
 * the very same [MqttPacket] objects the generated codec produces (same text policy, same payload
 * handling), so the difference to the generated codec is generated-code overhead only.
 */
object HandMqtt {
    fun decode(b: ReadBuffer): MqttPacket<SlicePayload> {
        val h = b.readByte().toInt() and 0xFF
        val len = readRemainingLength(b)
        if (len > b.remaining()) throw DecodeException("Hand", b.position(), "$len bytes", "${b.remaining()}")
        val end = b.position() + len
        return when (h ushr 4) {
            3 -> {
                val topic = b.readText(b.readShort().toInt() and 0xFFFF, Utf8.Strict)
                val pid = if (h and 0x06 != 0) PacketId(b.readShort().toUShort()) else null
                val payload = SlicePayload(b.readBytes(end - b.position()))
                MqttPacket.Publish(MqttFixedHeader(h.toUByte()), topic, pid, payload)
            }
            4 -> MqttPacket.PubAck(MqttFixedHeader(h.toUByte()), b.readShort().toUShort())
            1 -> {
                val protocolName = b.readText(b.readShort().toInt() and 0xFFFF, Utf8.Strict)
                val level = b.readByte().toUByte()
                val flags = MqttConnectFlags(b.readByte().toUByte())
                val keepAlive = b.readShort().toUShort()
                val clientId = b.readText(b.readShort().toInt() and 0xFFFF, Utf8.Strict)
                val willTopic = if (flags.willPresent) b.readText(b.readShort().toInt() and 0xFFFF, Utf8.Strict) else null
                val willPayload = if (flags.willPresent) readBinary(b) else null
                val username = if (flags.usernamePresent) b.readText(b.readShort().toInt() and 0xFFFF, Utf8.Strict) else null
                val password = if (flags.passwordPresent) readBinary(b) else null
                if (b.position() != end) throw DecodeException("Hand.Connect", b.position(), "end=$end", "${b.position()}")
                MqttPacket.Connect(
                    MqttFixedHeader(h.toUByte()),
                    protocolName,
                    level,
                    flags,
                    keepAlive,
                    clientId,
                    willTopic,
                    willPayload,
                    username,
                    password,
                )
            }
            else -> throw DecodeException("Hand", b.position(), "1, 3 or 4", "${h ushr 4}")
        }
    }

    private fun readBinary(b: ReadBuffer): BinaryData {
        val n = b.readShort().toInt() and 0xFFFF
        val dst = HEAP.allocate(n)
        val lim = b.limit()
        b.setLimit(b.position() + n)
        dst.write(b)
        b.setLimit(lim)
        dst.resetForRead()
        return BinaryData(ownedBytesFrom(dst))
    }

    fun readRemainingLength(b: ReadBuffer): Int {
        var value = 0
        var shift = 0
        repeat(4) {
            val e = b.readByte().toInt()
            value = value or ((e and 0x7F) shl shift)
            if (e and 0x80 == 0) return value
            shift += 7
        }
        throw DecodeException("Hand.remainingLength", b.position(), "<= 4 bytes", "5th byte")
    }

    fun writeRemainingLength(
        b: WriteBuffer,
        len: Int,
    ) {
        var v = len
        do {
            var e = v and 0x7F
            v = v ushr 7
            if (v > 0) e = e or 0x80
            b.writeByte(e.toByte())
        } while (v > 0)
    }

    fun encode(
        p: MqttPacket<SlicePayload>,
        b: WriteBuffer,
    ) {
        when (p) {
            is MqttPacket.Publish -> {
                val topicBytes = p.topic.utf8Size()
                val payload = p.payload.bytes
                val len = 2 + topicBytes + (if (p.packetId != null) 2 else 0) + payload.remaining()
                b.writeByte(p.header.raw.toByte())
                writeRemainingLength(b, len)
                b.writeShort(topicBytes.toShort())
                b.writeText(p.topic, Utf8.Strict)
                val pid = p.packetId
                if (pid != null) b.writeShort(pid.raw.toShort())
                val pos = payload.position()
                b.write(payload)
                payload.position(pos)
            }
            is MqttPacket.PubAck -> {
                b.writeByte(p.header.raw.toByte())
                b.writeByte(2)
                b.writeShort(p.packetIdentifier.toShort())
            }
            is MqttPacket.Connect -> {
                val f = p.connectFlags
                val name = p.protocolName.utf8Size()
                val client = p.clientId.utf8Size()
                val willTopic = if (f.willPresent) p.willTopic!!.utf8Size() else 0
                val willPayload = if (f.willPresent) p.willPayload!!.data.byteSize() else 0
                val user = if (f.usernamePresent) p.username!!.utf8Size() else 0
                val pass = if (f.passwordPresent) p.password!!.data.byteSize() else 0
                var len = 2 + name + 1 + 1 + 2 + 2 + client
                if (f.willPresent) len += 2 + willTopic + 2 + willPayload
                if (f.usernamePresent) len += 2 + user
                if (f.passwordPresent) len += 2 + pass
                b.writeByte(p.header.raw.toByte())
                writeRemainingLength(b, len)
                b.writeShort(name.toShort())
                b.writeText(p.protocolName, Utf8.Strict)
                b.writeByte(p.protocolLevel.toByte())
                b.writeByte(f.raw.toByte())
                b.writeShort(p.keepAliveSeconds.toShort())
                b.writeShort(client.toShort())
                b.writeText(p.clientId, Utf8.Strict)
                if (f.willPresent) {
                    b.writeShort(willTopic.toShort())
                    b.writeText(p.willTopic!!, Utf8.Strict)
                    b.writeShort(willPayload.toShort())
                    b.write(p.willPayload!!.data.asReadBuffer())
                }
                if (f.usernamePresent) {
                    b.writeShort(user.toShort())
                    b.writeText(p.username!!, Utf8.Strict)
                }
                if (f.passwordPresent) {
                    b.writeShort(pass.toShort())
                    b.write(p.password!!.data.asReadBuffer())
                }
            }
            else -> error("bench encodes PUBLISH, PUBACK and CONNECT only")
        }
    }
}

private val PUBLISH_CODEC = com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacketPublishCodec(SlicePayloadCodec)

/** What a generated dispatcher `encodeInto` would do: route to the variant's in-place encode. */
fun encodeInPlace(
    p: MqttPacket<SlicePayload>,
    out: com.ditchoom.buffer.PlatformBuffer,
) {
    when (p) {
        is MqttPacket.Publish -> PUBLISH_CODEC.encodeInto(out, p, EncodeContext.Empty)
        is MqttPacket.PubAck -> com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacketPubAckCodec.encodeInto(out, p, EncodeContext.Empty)
        is MqttPacket.Connect -> com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacketConnectCodec.encodeInto(out, p, EncodeContext.Empty)
        else -> error("bench encodes PUBLISH, PUBACK and CONNECT only")
    }
}
