package com.ditchoom.buffer.codec.test.protocols.simple

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object WideLengthFrameCodec : Codec<WideLengthFrame>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(5.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: WideLengthFrame, context: EncodeContext): WireSize = WireSize.exact(5.bytes) + WireSize.exact(value.length.toInt().bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WideLengthFrame {
    val lengthRaw = buffer.readInt()
    val length = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) lengthRaw else swapBytes(lengthRaw)).toUInt()
    val flags = buffer.readUByte()
    if (length > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = length.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val payload = buffer.readText(length.toInt(), context.textPolicy())
    return WideLengthFrame(length = length, flags = flags, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WideLengthFrame,
    context: EncodeContext,
  ) {
    val lengthRaw = value.length.toInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) lengthRaw else swapBytes(lengthRaw))
    buffer.writeUByte(value.flags)
    buffer.writeText(value.payload, context.textPolicy())
  }

  override fun sizeHint(`value`: WideLengthFrame, context: EncodeContext): Int = 5 + value.payload.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    val lengthB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val lengthB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val lengthB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val lengthB3 = stream.peekByte(baseOffset + __offset + 3).toInt() and 0xFF
    val length = ((lengthB0 shl 24) or (lengthB1 shl 16) or (lengthB2 shl 8) or lengthB3).toUInt()
    __offset += 4
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (length > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = length.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val payloadBytes = length.toInt()
    if (payloadBytes < 0 || payloadBytes > Int.MAX_VALUE - __offset) {
      throw FrameTooLargeException(declaredBytes = if (payloadBytes < 0) payloadBytes.toLong() else __offset.toLong() + payloadBytes, maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += payloadBytes
    return FrameSize.declared(0, __offset.toLong())
  }
}
