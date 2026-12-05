package com.ditchoom.buffer.codec.test.protocols.payload

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DEFAULT_TEXT_POLICY
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.Decoder
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int
import kotlin.String

public class MqttPublishV3Codec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : Codec<MqttPublishV3<P>> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttPublishV3<P> {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val header = MqttFixedHeader(buffer.readUByte())
    val topicPrefixRaw = buffer.readShort()
    val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
    val topicLength = topicPrefix.toInt()
    val topic = buffer.readText(topicLength, __textPolicy)
    val packetId = PacketId(buffer.readUShort())
    val payload = payloadCodec.decode(buffer, context)
    return MqttPublishV3<P>(header = header, topic = topic, packetId = packetId, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttPublishV3<P>,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    buffer.writeUByte(value.header.raw)
    val topicSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val topicBodyStart = buffer.position()
    buffer.writeText(value.topic, __textPolicy)
    val topicEndPosition = buffer.position()
    val topicByteCount = topicEndPosition - topicBodyStart
    if (topicByteCount > 65_535) {
      throw EncodeException(fieldPath = "MqttPublishV3.topic", reason = """UTF-8 byte length ${topicByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(topicSizePosition)
    val topicPrefix = topicByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefix.toShort() else swapBytes(topicPrefix.toShort()))
    buffer.position(topicEndPosition)
    buffer.writeUShort(value.packetId.raw)
    payloadCodec.encode(buffer, value.payload, context)
  }

  override fun wireSize(`value`: MqttPublishV3<P>, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: MqttPublishV3<P>, context: EncodeContext): Int = 5 + value.topic.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult = Companion.peekFrameSize(stream, baseOffset)

  public class Partial<P : Payload> internal constructor(
    public val `header`: MqttFixedHeader,
    public val topic: String,
    public val packetId: PacketId,
    private val buffer: ReadBuffer,
    private val context: DecodeContext,
  ) {
    public fun complete(payloadCodec: Decoder<P>): MqttPublishV3<P> {
      val payload = payloadCodec.decode(buffer, context)
      return MqttPublishV3<P>(header = header, topic = topic, packetId = packetId, payload = payload)
    }
  }

  public companion object : FrameDetector {
    override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult = PeekResult.NoFraming

    public fun <P : Payload> partial(buffer: ReadBuffer, context: DecodeContext): Partial<P> {
      val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
      val header = MqttFixedHeader(buffer.readUByte())
      val topicPrefixRaw = buffer.readShort()
      val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
      val topicLength = topicPrefix.toInt()
      val topic = buffer.readText(topicLength, __textPolicy)
      val packetId = PacketId(buffer.readUShort())
      return Partial<P>(header = header, topic = topic, packetId = packetId, buffer = buffer, context = context)
    }
  }
}
