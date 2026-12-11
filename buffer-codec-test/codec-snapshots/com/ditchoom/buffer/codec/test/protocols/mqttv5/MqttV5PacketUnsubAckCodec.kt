package com.ditchoom.buffer.codec.test.protocols.mqttv5

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.StagedParts
import com.ditchoom.buffer.codec.WhenFieldMissingException
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.test.protocols.mqttv5.unsuback.V5UnsubAckReasonCode
import com.ditchoom.buffer.codec.test.protocols.mqttv5.unsuback.V5UnsubAckReasonCodeCodec
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int
import kotlin.Suppress

public object MqttV5PacketUnsubAckCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Packet.UnsubAck {
    val header = MqttFixedHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("UnsubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val packetIdentifierRaw = buffer.readShort()
      val packetIdentifier = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw)).toUShort()
      val reasonCode: V5UnsubAckReasonCode? = if (buffer.remaining() >= 1) V5UnsubAckReasonCodeCodec.decode(buffer, context) else null
      val properties: V5PropertyBag? = if (buffer.remaining() >= 1) V5PropertyBagCodec.decode(buffer, context) else null
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("UnsubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.UnsubAck(header = header, packetIdentifier = packetIdentifier, reasonCode = reasonCode, properties = properties)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: MqttFixedHeader,
    context: DecodeContext,
  ): MqttV5Packet.UnsubAck {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("UnsubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val packetIdentifierRaw = buffer.readShort()
      val packetIdentifier = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw)).toUShort()
      val reasonCode: V5UnsubAckReasonCode? = if (buffer.remaining() >= 1) V5UnsubAckReasonCodeCodec.decode(buffer, context) else null
      val properties: V5PropertyBag? = if (buffer.remaining() >= 1) V5PropertyBagCodec.decode(buffer, context) else null
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("UnsubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.UnsubAck(header = header, packetIdentifier = packetIdentifier, reasonCode = reasonCode, properties = properties)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: MqttV5Packet.UnsubAck,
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
    if (value.reasonCode != null) {
      val reasonCodeValue = value.reasonCode ?: throw EncodeException(fieldPath = "UnsubAck.reasonCode", reason = "@When(\"remaining >= 1\") predicate is true but field is null")
      V5UnsubAckReasonCodeCodec.encode(buffer, reasonCodeValue, context)
    }
    if (value.properties != null) {
      val propertiesValue = value.properties ?: throw EncodeException(fieldPath = "UnsubAck.properties", reason = "@When(\"remaining >= 1\") predicate is true but field is null")
      V5PropertyBagCodec.encode(buffer, propertiesValue, context)
    }
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.UnsubAck,
    context: EncodeContext,
  ) {
    val __reasonCodeBytes = if (value.reasonCode != null) {
      val reasonCodeValue = value.reasonCode ?: throw WhenFieldMissingException("UnsubAck.reasonCode", "remaining >= 1")
      val __reasonCodeContentRange = V5UnsubAckReasonCodeCodec.wireSize(reasonCodeValue, context)
      if (!__reasonCodeContentRange.isExact) return encodeIntoStaged(buffer, value, context)
      val __reasonCodeContent = __reasonCodeContentRange.min.inWholeBytes.toInt()
      __reasonCodeContent
    } else {
      0
    }
    val __propertiesBytes = if (value.properties != null) {
      val propertiesValue = value.properties ?: throw WhenFieldMissingException("UnsubAck.properties", "remaining >= 1")
      val __propertiesContentRange = V5PropertyBagCodec.wireSize(propertiesValue, context)
      if (!__propertiesContentRange.isExact) return encodeIntoStaged(buffer, value, context)
      val __propertiesContent = __propertiesContentRange.min.inWholeBytes.toInt()
      __propertiesContent
    } else {
      0
    }
    val __bodyBytes = 2 + __reasonCodeBytes + __propertiesBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val packetIdentifierRaw = value.packetIdentifier.toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw))
    if (value.reasonCode != null) {
      val reasonCodeValue = value.reasonCode ?: throw WhenFieldMissingException("UnsubAck.reasonCode", "remaining >= 1")
      V5UnsubAckReasonCodeCodec.encode(buffer, reasonCodeValue, context)
    }
    if (value.properties != null) {
      val propertiesValue = value.properties ?: throw WhenFieldMissingException("UnsubAck.properties", "remaining >= 1")
      V5PropertyBagCodec.encode(buffer, propertiesValue, context)
    }
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("UnsubAck.@FramedBy", __bodyBytes, __written)
  }

  @Suppress("NAME_SHADOWING")
  private fun encodeIntoStaged(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.UnsubAck,
    context: EncodeContext,
  ) {
    val __staged = StagedParts.acquire()
    try {
      val __reasonCodeBytes = if (value.reasonCode != null) {
        val reasonCodeValue = value.reasonCode ?: throw WhenFieldMissingException("UnsubAck.reasonCode", "remaining >= 1")
        val __reasonCodeContent = __staged.stage(V5UnsubAckReasonCodeCodec, reasonCodeValue, context, buffer.byteOrder)
        __reasonCodeContent
      } else {
        0
      }
      val __propertiesBytes = if (value.properties != null) {
        val propertiesValue = value.properties ?: throw WhenFieldMissingException("UnsubAck.properties", "remaining >= 1")
        val __propertiesContent = __staged.stage(V5PropertyBagCodec, propertiesValue, context, buffer.byteOrder)
        __propertiesContent
      } else {
        0
      }
      val __bodyBytes = 2 + __reasonCodeBytes + __propertiesBytes
      buffer.writeUByte(value.header.raw)
      MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      val packetIdentifierRaw = value.packetIdentifier.toShort()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw))
      if (value.reasonCode != null) {
        val reasonCodeValue = value.reasonCode ?: throw WhenFieldMissingException("UnsubAck.reasonCode", "remaining >= 1")
        __staged.writeNext(buffer)
      }
      if (value.properties != null) {
        val propertiesValue = value.properties ?: throw WhenFieldMissingException("UnsubAck.properties", "remaining >= 1")
        __staged.writeNext(buffer)
      }
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("UnsubAck.@FramedBy", __bodyBytes, __written)
    } finally {
      __staged.release()
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
