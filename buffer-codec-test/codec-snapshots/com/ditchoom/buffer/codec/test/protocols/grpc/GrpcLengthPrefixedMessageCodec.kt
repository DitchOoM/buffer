package com.ditchoom.buffer.codec.test.protocols.grpc

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.RegionPastLimitException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryDataCodec
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object GrpcLengthPrefixedMessageCodec : Codec<GrpcLengthPrefixedMessage>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): GrpcLengthPrefixedMessage {
    val compressedFlag = buffer.readUByte()
    val messagePrefixRaw = buffer.readInt()
    val messagePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) messagePrefixRaw else swapBytes(messagePrefixRaw)).toUInt()
    if (messagePrefix > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = messagePrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    val messageLength = messagePrefix.toInt()
    if (messageLength > buffer.remaining()) {
      throw RegionPastLimitException("GrpcLengthPrefixedMessage.message", buffer.position(), messageLength, buffer.remaining())
    }
    val __messageOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + messageLength)
    val message = try {
      BinaryDataCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(__messageOuterLimit)
    }
    return GrpcLengthPrefixedMessage(compressedFlag = compressedFlag, message = message)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: GrpcLengthPrefixedMessage,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.compressedFlag)
    val messageSizePosition = buffer.position()
    repeat(4) { buffer.writeUByte(0u) }
    val messageBodyStart = buffer.position()
    BinaryDataCodec.encode(buffer, value.message, context)
    val messageEndPosition = buffer.position()
    val messageByteCount = messageEndPosition - messageBodyStart
    buffer.position(messageSizePosition)
    val messagePrefix = messageByteCount.toUInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) messagePrefix.toInt() else swapBytes(messagePrefix.toInt()))
    buffer.position(messageEndPosition)
  }

  override fun wireSize(`value`: GrpcLengthPrefixedMessage, context: EncodeContext): WireSize {
    val __messageSize = 4 + BinaryDataCodec.wireSize(value.message, context).fold(exact = { it }) { return WireSize.Unknown }
    return WireSize.exact(1 + __messageSize)
  }

  override fun sizeHint(`value`: GrpcLengthPrefixedMessage, context: EncodeContext): Int = 5

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    val messagePrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val messagePrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val messagePrefixB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val messagePrefixB3 = stream.peekByte(baseOffset + __offset + 3).toInt() and 0xFF
    val messagePrefix = ((messagePrefixB0 shl 24) or (messagePrefixB1 shl 16) or (messagePrefixB2 shl 8) or messagePrefixB3).toUInt()
    if (messagePrefix > (Int.MAX_VALUE - __offset - 4).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 4 + messagePrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 4 + messagePrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
