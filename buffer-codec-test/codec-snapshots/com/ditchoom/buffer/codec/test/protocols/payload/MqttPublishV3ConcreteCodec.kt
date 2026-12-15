package com.ditchoom.buffer.codec.test.protocols.payload

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUShort
import kotlin.Int
import kotlin.String

public object MqttPublishV3ConcreteCodec : Codec<MqttPublishV3Concrete> {
  override val wireSize: WireSize =
      WireSize.exact(5.bytes) + WireSize.atMost(65_535.bytes) + JpegImageCodec.wireSize

  override fun wireSize(`value`: MqttPublishV3Concrete, context: EncodeContext): WireSize = WireSize.exact(5.bytes) + WireSize.text(value.topic.length, Utf8.Strict) + JpegImageCodec.wireSize(value.payload, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttPublishV3Concrete {
    val header = MqttFixedHeader(buffer.readUByte())
    val topicPrefixRaw = buffer.readShort()
    val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
    val topicLength = topicPrefix.toInt()
    val topic = buffer.readText(topicLength, context.textPolicy())
    val packetId = PacketId(buffer.readUShort())
    val payload = JpegImageCodec.decode(buffer, context)
    return MqttPublishV3Concrete(header = header, topic = topic, packetId = packetId, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttPublishV3Concrete,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.header.raw)
    val topicSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val topicBodyStart = buffer.position()
    buffer.writeText(value.topic, context.textPolicy())
    val topicEndPosition = buffer.position()
    val topicByteCount = topicEndPosition - topicBodyStart
    if (topicByteCount > 65_535) {
      throw EncodeException(fieldPath = "MqttPublishV3Concrete.topic", reason = """UTF-8 byte length ${topicByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(topicSizePosition)
    val topicPrefix = topicByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefix.toShort() else swapBytes(topicPrefix.toShort()))
    buffer.position(topicEndPosition)
    buffer.writeUShort(value.packetId.raw)
    JpegImageCodec.encode(buffer, value.payload, context)
  }

  override fun sizeHint(`value`: MqttPublishV3Concrete, context: EncodeContext): Int = 5 + value.topic.length

  public fun partial(buffer: ReadBuffer, context: DecodeContext): Partial {
    val header = MqttFixedHeader(buffer.readUByte())
    val topicPrefixRaw = buffer.readShort()
    val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
    val topicLength = topicPrefix.toInt()
    val topic = buffer.readText(topicLength, context.textPolicy())
    val packetId = PacketId(buffer.readUShort())
    return Partial(header = header, topic = topic, packetId = packetId, buffer = buffer, context = context)
  }

  public class Partial internal constructor(
    public val `header`: MqttFixedHeader,
    public val topic: String,
    public val packetId: PacketId,
    private val buffer: ReadBuffer,
    private val context: DecodeContext,
  ) {
    public fun complete(): MqttPublishV3Concrete {
      val payload = JpegImageCodec.decode(buffer, context)
      return MqttPublishV3Concrete(header = header, topic = topic, packetId = packetId, payload = payload)
    }
  }
}
