package com.ditchoom.buffer.codec.test.protocols.mqttv5

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.StagedParts
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.test.protocols.mqttv5.suback.V5SubAckReasonCode
import com.ditchoom.buffer.codec.test.protocols.mqttv5.suback.V5SubAckReasonCodeCodec
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int
import kotlin.Suppress
import kotlin.Throwable

public object MqttV5PacketSubAckCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Packet.SubAck {
    val header = MqttFixedHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("SubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val packetIdentifierRaw = buffer.readShort()
      val packetIdentifier = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw)).toUShort()
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val reasonCodes = mutableListOf<V5SubAckReasonCode>()
      while (buffer.position() < buffer.limit()) {
        reasonCodes += V5SubAckReasonCodeCodec.decode(buffer, context)
      }
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("SubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.SubAck(header = header, packetIdentifier = packetIdentifier, properties = properties, reasonCodes = reasonCodes)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: MqttFixedHeader,
    context: DecodeContext,
  ): MqttV5Packet.SubAck {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("SubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val packetIdentifierRaw = buffer.readShort()
      val packetIdentifier = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw)).toUShort()
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val reasonCodes = mutableListOf<V5SubAckReasonCode>()
      while (buffer.position() < buffer.limit()) {
        reasonCodes += V5SubAckReasonCodeCodec.decode(buffer, context)
      }
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("SubAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.SubAck(header = header, packetIdentifier = packetIdentifier, properties = properties, reasonCodes = reasonCodes)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: MqttV5Packet.SubAck,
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
    for (__elem in value.reasonCodes) {
      V5SubAckReasonCodeCodec.encode(buffer, __elem, context)
    }
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  @Suppress("NAME_SHADOWING")
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.SubAck,
    context: EncodeContext,
  ) {
    val __staged = StagedParts.acquire()
    try {
      val __propertiesContent = __staged.stage(V5PropertyBagCodec, value.properties, context, buffer.byteOrder)
      val __propertiesBytes = __propertiesContent
      val __reasonCodesBytes = __staged.stage(buffer.byteOrder) { buffer ->
        for (__elem in value.reasonCodes) {
          V5SubAckReasonCodeCodec.encode(buffer, __elem, context)
        }
      }
      val __bodyBytes = 2 + __propertiesBytes + __reasonCodesBytes
      buffer.writeUByte(value.header.raw)
      MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      val packetIdentifierRaw = value.packetIdentifier.toShort()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) packetIdentifierRaw else swapBytes(packetIdentifierRaw))
      __staged.writeNext(buffer)
      __staged.writeNext(buffer)
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("SubAck.@FramedBy", __bodyBytes, __written)
    } finally {
      __staged.release()
    }
  }

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    if (stream.available() - baseOffset < 2) return PeekResult.NeedsMoreData
    val __framingPeek = stream.peekBuffer(baseOffset + 1, 5) ?: return PeekResult.NeedsMoreData
    try {
      val __framingPeekStart = __framingPeek.position()
      val __framingLength = try {
        MqttRemainingLengthCodec.decode(__framingPeek, DecodeContext.Empty)
      } catch (__e: Throwable) {
        when (__e::class.simpleName) {
          "BufferUnderflowException", "IndexOutOfBoundsException", "ArrayIndexOutOfBoundsException" -> return PeekResult.NeedsMoreData
          else -> throw __e
        }
      }
      val __framingPrefixWidth = __framingPeek.position() - __framingPeekStart
      val __total = declaredFrameBytes(1 + __framingPrefixWidth, __framingLength.toLong())
      return if (stream.available() - baseOffset >= __total) PeekResult.Complete(__total) else PeekResult.NeedsMoreData
    } finally {
      (__framingPeek as? PlatformBuffer)?.freeNativeMemory()
    }
  }
}
