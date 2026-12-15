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
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import kotlin.Int

public object SignedLengthFromFrameCodec : Codec<SignedLengthFromFrame>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(2.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: SignedLengthFromFrame, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.exact(value.length.toInt().bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): SignedLengthFromFrame {
    val __batch1Raw = buffer.readShort().toInt() and 0xFFFF
    val __batch1 = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch1Raw else swapBytes(__batch1Raw.toShort()).toInt() and 0xFFFF
    val length = (__batch1 ushr 8 and 0xFF).toByte()
    val flags = (__batch1 and 0xFF).toUByte()
    if (length < 0) {
      throw FrameTooLargeException(declaredBytes = length.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val payload = buffer.readText(length.toInt(), context.textPolicy())
    return SignedLengthFromFrame(length = length, flags = flags, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SignedLengthFromFrame,
    context: EncodeContext,
  ) {
    val __batch2 = (((value.length.toInt() and 0xFF) shl 8) or (value.flags.toInt() and 0xFF)).toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch2 else swapBytes(__batch2))
    buffer.writeText(value.payload, context.textPolicy())
  }

  override fun sizeHint(`value`: SignedLengthFromFrame, context: EncodeContext): Int = 2 + value.payload.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    val length = stream.peekByte(baseOffset + __offset)
    __offset += 1
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (length < 0) {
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
