package com.ditchoom.buffer.codec.test.protocols.mqtt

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
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object MqttPacketConnAckCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttPacket.ConnAck {
    val header = MqttFixedHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("ConnAck.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val __batch1Raw = buffer.readShort().toInt() and 0xFFFF
      val __batch1 = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch1Raw else swapBytes(__batch1Raw.toShort()).toInt() and 0xFFFF
      val connectAckFlags = (__batch1 ushr 8 and 0xFF).toUByte()
      val returnCode = (__batch1 and 0xFF).toUByte()
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("ConnAck.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      MqttPacket.ConnAck(header = header, connectAckFlags = connectAckFlags, returnCode = returnCode)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: MqttFixedHeader,
    context: DecodeContext,
  ): MqttPacket.ConnAck {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("ConnAck.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val __batch2Raw = buffer.readShort().toInt() and 0xFFFF
      val __batch2 = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch2Raw else swapBytes(__batch2Raw.toShort()).toInt() and 0xFFFF
      val connectAckFlags = (__batch2 ushr 8 and 0xFF).toUByte()
      val returnCode = (__batch2 and 0xFF).toUByte()
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("ConnAck.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      MqttPacket.ConnAck(header = header, connectAckFlags = connectAckFlags, returnCode = returnCode)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: MqttPacket.ConnAck,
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
    val __batch3 = (((value.connectAckFlags.toInt() and 0xFF) shl 8) or (value.returnCode.toInt() and 0xFF)).toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch3 else swapBytes(__batch3))
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttPacket.ConnAck,
    context: EncodeContext,
  ) {
    val __bodyBytes = 2
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val __batch4 = (((value.connectAckFlags.toInt() and 0xFF) shl 8) or (value.returnCode.toInt() and 0xFF)).toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch4 else swapBytes(__batch4))
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("ConnAck.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
