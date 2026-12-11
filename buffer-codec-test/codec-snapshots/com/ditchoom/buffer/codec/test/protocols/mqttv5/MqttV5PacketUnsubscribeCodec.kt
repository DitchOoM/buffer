package com.ditchoom.buffer.codec.test.protocols.mqttv5

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.StagedParts
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttUnsubscribeTopic
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttUnsubscribeTopicCodec
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int
import kotlin.Suppress

public object MqttV5PacketUnsubscribeCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Packet.Unsubscribe {
    val header = MqttFixedHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("Unsubscribe.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val packetIdentifierRaw = buffer.readShort()
      val packetIdentifier = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw)).toUShort()
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val topics = mutableListOf<MqttUnsubscribeTopic>()
      while (buffer.position() < buffer.limit()) {
        topics += MqttUnsubscribeTopicCodec.decode(buffer, context)
      }
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("Unsubscribe.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      MqttV5Packet.Unsubscribe(header = header, packetIdentifier = packetIdentifier, properties = properties, topics = topics)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: MqttFixedHeader,
    context: DecodeContext,
  ): MqttV5Packet.Unsubscribe {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("Unsubscribe.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val packetIdentifierRaw = buffer.readShort()
      val packetIdentifier = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw)).toUShort()
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val topics = mutableListOf<MqttUnsubscribeTopic>()
      while (buffer.position() < buffer.limit()) {
        topics += MqttUnsubscribeTopicCodec.decode(buffer, context)
      }
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("Unsubscribe.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      MqttV5Packet.Unsubscribe(header = header, packetIdentifier = packetIdentifier, properties = properties, topics = topics)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: MqttV5Packet.Unsubscribe,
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
    val packetIdentifierRaw = value.packetIdentifier.toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw))
    V5PropertyBagCodec.encode(buffer, value.properties, context)
    for (__elem in value.topics) {
      MqttUnsubscribeTopicCodec.encode(buffer, __elem, context)
    }
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  @Suppress("NAME_SHADOWING")
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.Unsubscribe,
    context: EncodeContext,
  ) {
    val __staged = StagedParts.acquire()
    try {
      val __propertiesContent = __staged.stage(V5PropertyBagCodec, value.properties, context, buffer.byteOrder)
      val __propertiesBytes = __propertiesContent
      val __topicsBytes = __staged.stage(buffer.byteOrder) { buffer ->
        for (__elem in value.topics) {
          MqttUnsubscribeTopicCodec.encode(buffer, __elem, context)
        }
      }
      val __bodyBytes = 2 + __propertiesBytes + __topicsBytes
      buffer.writeUByte(value.header.raw)
      MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      val packetIdentifierRaw = value.packetIdentifier.toShort()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw))
      __staged.writeNext(buffer)
      __staged.writeNext(buffer)
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("Unsubscribe.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
    } finally {
      __staged.release()
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
