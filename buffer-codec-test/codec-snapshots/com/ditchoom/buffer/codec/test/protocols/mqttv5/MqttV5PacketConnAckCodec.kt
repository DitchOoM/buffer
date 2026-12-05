package com.ditchoom.buffer.codec.test.protocols.mqttv5

import com.ditchoom.buffer.BufferFactory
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
import com.ditchoom.buffer.codec.test.protocols.mqttv5.connack.V5ConnectReasonCodeCodec
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int
import kotlin.Suppress
import kotlin.Throwable

public object MqttV5PacketConnAckCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Packet.ConnAck {
    val header = MqttFixedHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("ConnAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val connectAckFlags = buffer.readUByte()
      val reasonCode = V5ConnectReasonCodeCodec.decode(buffer, context)
      val properties = V5PropertyBagCodec.decode(buffer, context)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("ConnAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.ConnAck(header = header, connectAckFlags = connectAckFlags, reasonCode = reasonCode, properties = properties)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: MqttFixedHeader,
    context: DecodeContext,
  ): MqttV5Packet.ConnAck {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("ConnAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val connectAckFlags = buffer.readUByte()
      val reasonCode = V5ConnectReasonCodeCodec.decode(buffer, context)
      val properties = V5PropertyBagCodec.decode(buffer, context)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("ConnAck.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.ConnAck(header = header, connectAckFlags = connectAckFlags, reasonCode = reasonCode, properties = properties)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: MqttV5Packet.ConnAck,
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
    buffer.writeUByte(value.connectAckFlags)
    V5ConnectReasonCodeCodec.encode(buffer, value.reasonCode, context)
    V5PropertyBagCodec.encode(buffer, value.properties, context)
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.ConnAck,
    context: EncodeContext,
  ) {
    val __reasonCodeContent = V5ConnectReasonCodeCodec.wireSize(value.reasonCode, context).fold(exact = { it }) { return encodeIntoStaged(buffer, value, context) }
    val __reasonCodeBytes = __reasonCodeContent
    val __propertiesContent = V5PropertyBagCodec.wireSize(value.properties, context).fold(exact = { it }) { return encodeIntoStaged(buffer, value, context) }
    val __propertiesBytes = __propertiesContent
    val __bodyBytes = 1 + __reasonCodeBytes + __propertiesBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    buffer.writeUByte(value.connectAckFlags)
    V5ConnectReasonCodeCodec.encode(buffer, value.reasonCode, context)
    V5PropertyBagCodec.encode(buffer, value.properties, context)
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("ConnAck.@FramedBy", __bodyBytes, __written)
  }

  @Suppress("NAME_SHADOWING")
  private fun encodeIntoStaged(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.ConnAck,
    context: EncodeContext,
  ) {
    val __staged = StagedParts.acquire()
    try {
      val __reasonCodeContent = __staged.stage(V5ConnectReasonCodeCodec, value.reasonCode, context, buffer.byteOrder)
      val __reasonCodeBytes = __reasonCodeContent
      val __propertiesContent = __staged.stage(V5PropertyBagCodec, value.properties, context, buffer.byteOrder)
      val __propertiesBytes = __propertiesContent
      val __bodyBytes = 1 + __reasonCodeBytes + __propertiesBytes
      buffer.writeUByte(value.header.raw)
      MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      buffer.writeUByte(value.connectAckFlags)
      __staged.writeNext(buffer)
      __staged.writeNext(buffer)
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("ConnAck.@FramedBy", __bodyBytes, __written)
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
