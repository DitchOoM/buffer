package bench.mqtt

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttConnectFlags
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacket
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacketCodec
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryData
import com.ditchoom.buffer.codec.test.protocols.payload.PacketId

enum class Kind { PUBLISH_16, PUBLISH_1K, CONNECT, PUBACK }

enum class Text { ASCII, CJK }

val GENERATED: MqttPacketCodec<SlicePayload> = MqttPacketCodec(SlicePayloadCodec)

private fun topic(t: Text) =
    when (t) {
        Text.ASCII -> "sensors/building-7/floor-3/room-12/temperature" // 46 B
        Text.CJK -> "传感器/七号楼/三层/十二号房间/温度" // 46 B
    }

private fun payloadOf(n: Int): PlatformBuffer =
    BufferFactory.Default.allocate(n.bytes).apply {
        for (i in 0 until n) writeByte((i * 31).toByte())
        resetForRead()
    }

/** One logical message per index; QoS 1 PUBLISH, so every PUBLISH carries a packet id. */
class MqttFixtures(
    val kind: Kind,
    val text: Text,
) {
    private val payload16 = payloadOf(16)
    private val payload1k = payloadOf(1024)
    private val will = BinaryData(ByteArray(24) { it.toByte() })
    private val password = BinaryData(ByteArray(16) { (it * 7).toByte() })

    fun packet(i: Int): MqttPacket<SlicePayload> {
        val pid = ((i % 65_535) + 1).toUShort()
        return when (kind) {
            Kind.PUBLISH_16, Kind.PUBLISH_1K -> {
                val src = if (kind == Kind.PUBLISH_16) payload16 else payload1k
                MqttPacket.Publish(MqttFixedHeader(0x32u), topic(text), PacketId(pid), SlicePayload(src.slice()))
            }
            Kind.PUBACK -> MqttPacket.PubAck(MqttFixedHeader(0x40u), pid)
            Kind.CONNECT ->
                MqttPacket.Connect(
                    header = MqttFixedHeader(0x10u),
                    protocolName = "MQTT",
                    protocolLevel = 4u,
                    connectFlags = MqttConnectFlags(0xC6u), // clean session + will + username + password
                    keepAliveSeconds = 60u,
                    clientId = if (text == Text.ASCII) "client-000123-ab" else "客户端-壹贰叁",
                    willTopic = if (text == Text.ASCII) "clients/000123/status" else "客户端/壹贰叁/状态",
                    willPayload = will,
                    username = if (text == Text.ASCII) "user@example.com" else "用户名@例子",
                    password = password,
                )
        }
    }

    fun kx(i: Int): Pair<Int, Any> {
        val pid = ((i % 65_535) + 1).toShort()
        return when (kind) {
            Kind.PUBLISH_16, Kind.PUBLISH_1K -> {
                val n = if (kind == Kind.PUBLISH_16) 16 else 1024
                0x32 to KxPublish(topic(text), pid, ByteArray(n) { (it * 31).toByte() })
            }
            Kind.PUBACK -> 0x40 to KxPubAck(pid)
            Kind.CONNECT ->
                0x10 to
                    KxConnect(
                        "MQTT",
                        4,
                        0xC6.toByte(),
                        60,
                        if (text == Text.ASCII) "client-000123-ab" else "客户端-壹贰叁",
                        if (text == Text.ASCII) "clients/000123/status" else "客户端/壹贰叁/状态",
                        ByteArray(24) { it.toByte() },
                        if (text == Text.ASCII) "user@example.com" else "用户名@例子",
                        ByteArray(16) { (it * 7).toByte() },
                    )
        }
    }
}
