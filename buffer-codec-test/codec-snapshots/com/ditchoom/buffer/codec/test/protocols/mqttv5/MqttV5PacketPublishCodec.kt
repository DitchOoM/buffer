package com.ditchoom.buffer.codec.test.protocols.mqttv5

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.Decoder
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.LengthPrefixOverflowException
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.codec.StagedParts
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.test.protocols.payload.PacketId
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUShort
import kotlin.Int
import kotlin.String
import kotlin.Suppress

public class MqttV5PacketPublishCodec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Packet.Publish<P> {
    val header = MqttFixedHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("Publish.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val topicPrefixRaw = buffer.readShort()
      val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
      val topicLength = topicPrefix.toInt()
      val topic = buffer.readText(topicLength, context.textPolicy())
      val packetId: PacketId? = if (header.qosGreaterThanZero) PacketId(buffer.readUShort()) else null
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val payload = payloadCodec.decode(buffer, context)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("Publish.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      MqttV5Packet.Publish<P>(header = header, topic = topic, packetId = packetId, properties = properties, payload = payload)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: MqttFixedHeader,
    context: DecodeContext,
  ): MqttV5Packet.Publish<P> {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("Publish.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val topicPrefixRaw = buffer.readShort()
      val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
      val topicLength = topicPrefix.toInt()
      val topic = buffer.readText(topicLength, context.textPolicy())
      val packetId: PacketId? = if (header.qosGreaterThanZero) PacketId(buffer.readUShort()) else null
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val payload = payloadCodec.decode(buffer, context)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("Publish.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      MqttV5Packet.Publish<P>(header = header, topic = topic, packetId = packetId, properties = properties, payload = payload)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: MqttV5Packet.Publish<P>,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer = FramedEncoder.encode(
    factory = factory,
    framingCodec = MqttRemainingLengthCodec,
    context = context,
    headerWireWidth = 1,
    writeHeader = { buffer ->
      buffer.writeUByte(value.header.raw)
    },
  ) { buffer ->
    val topicSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val topicBodyStart = buffer.position()
    buffer.writeText(value.topic, context.textPolicy())
    val topicEndPosition = buffer.position()
    val topicByteCount = topicEndPosition - topicBodyStart
    if (topicByteCount > 65_535) {
      throw EncodeException(fieldPath = "Publish.topic", reason = """UTF-8 byte length ${topicByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(topicSizePosition)
    val topicPrefix = topicByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefix.toShort() else swapBytes(topicPrefix.toShort()))
    buffer.position(topicEndPosition)
    if (value.header.qosGreaterThanZero) {
      val packetIdValue = value.packetId ?: throw EncodeException(fieldPath = "Publish.packetId", reason = "@When(\"header.qosGreaterThanZero\") predicate is true but field is null")
      buffer.writeUShort(packetIdValue.raw)
    }
    V5PropertyBagCodec.encode(buffer, value.properties, context)
    payloadCodec.encode(buffer, value.payload, context)
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.Publish<P>,
    context: EncodeContext,
  ) {
    val __topicContent = context.textPolicy().size(value.topic)
    if (__topicContent > 65_535) throw LengthPrefixOverflowException("Publish.topic", (__topicContent).bytes, (65_535L).bytes)
    val __topicBytes = 2 + __topicContent
    val __packetIdBytes = (if (value.header.qosGreaterThanZero) 2 else 0)
    val __propertiesContent = V5PropertyBagCodec.wireSize(value.properties, context).exactBytesOrElse { return encodeIntoStaged(buffer, value, context) }
    val __propertiesBytes = __propertiesContent
    val __payloadContent = payloadCodec.wireSize(value.payload, context).exactBytesOrElse { return encodeIntoStaged(buffer, value, context) }
    val __payloadBytes = __payloadContent
    val __bodyBytes = 0 + __topicBytes + __packetIdBytes + __propertiesBytes + __payloadBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val __topicPrefix = (__topicBytes - 2).toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __topicPrefix.toShort() else swapBytes(__topicPrefix.toShort()))
    buffer.writeText(value.topic, context.textPolicy())
    if (value.header.qosGreaterThanZero) {
      val packetIdValue = value.packetId ?: throw EncodeException(fieldPath = "Publish.packetId", reason = "@When(\"header.qosGreaterThanZero\") predicate is true but field is null")
      buffer.writeUShort(packetIdValue.raw)
    }
    V5PropertyBagCodec.encode(buffer, value.properties, context)
    payloadCodec.encode(buffer, value.payload, context)
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("Publish.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
  }

  @Suppress("NAME_SHADOWING")
  private fun encodeIntoStaged(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.Publish<P>,
    context: EncodeContext,
  ) {
    val __staged = StagedParts.acquire()
    try {
      val __topicContent = context.textPolicy().size(value.topic)
      if (__topicContent > 65_535) throw LengthPrefixOverflowException("Publish.topic", (__topicContent).bytes, (65_535L).bytes)
      val __topicBytes = 2 + __topicContent
      val __packetIdBytes = (if (value.header.qosGreaterThanZero) 2 else 0)
      val __propertiesContent = __staged.stage(V5PropertyBagCodec, value.properties, context, buffer.byteOrder)
      val __propertiesBytes = __propertiesContent
      val __payloadContent = __staged.stage(payloadCodec, value.payload, context, buffer.byteOrder)
      val __payloadBytes = __payloadContent
      val __bodyBytes = 0 + __topicBytes + __packetIdBytes + __propertiesBytes + __payloadBytes
      buffer.writeUByte(value.header.raw)
      MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      val __topicPrefix = (__topicBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __topicPrefix.toShort() else swapBytes(__topicPrefix.toShort()))
      buffer.writeText(value.topic, context.textPolicy())
      if (value.header.qosGreaterThanZero) {
        val packetIdValue = value.packetId ?: throw EncodeException(fieldPath = "Publish.packetId", reason = "@When(\"header.qosGreaterThanZero\") predicate is true but field is null")
        buffer.writeUShort(packetIdValue.raw)
      }
      __staged.writeNext(buffer)
      __staged.writeNext(buffer)
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("Publish.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
    } finally {
      __staged.release()
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = Companion.frameSize(stream, baseOffset)

  public class Partial<P : Payload> internal constructor(
    public val `header`: MqttFixedHeader,
    public val topic: String,
    public val packetId: PacketId?,
    public val properties: V5PropertyBag,
    private val outerLimit: Int,
    private val buffer: ReadBuffer,
    private val context: DecodeContext,
  ) {
    public fun complete(payloadCodec: Decoder<P>): MqttV5Packet.Publish<P> = try {
      val payload = payloadCodec.decode(buffer, context)
      MqttV5Packet.Publish<P>(header = header, topic = topic, packetId = packetId, properties = properties, payload = payload)
    } finally {
      buffer.setLimit(outerLimit)
    }
  }

  public companion object : FrameDetector {
    override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })

    public fun <P : Payload> partial(buffer: ReadBuffer, context: DecodeContext): Partial<P> {
      val header = MqttFixedHeader(buffer.readUByte())
      val __framingOuterLimit = buffer.limit()
      val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
      if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
        throw FramedBodyTruncatedException("Publish.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
      }
      MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
      val topicPrefixRaw = buffer.readShort()
      val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
      val topicLength = topicPrefix.toInt()
      val topic = buffer.readText(topicLength, context.textPolicy())
      val packetId: PacketId? = if (header.qosGreaterThanZero) PacketId(buffer.readUShort()) else null
      val properties = V5PropertyBagCodec.decode(buffer, context)
      return Partial<P>(header = header, topic = topic, packetId = packetId, properties = properties, outerLimit = __framingOuterLimit, buffer = buffer, context = context)
    }
  }
}
