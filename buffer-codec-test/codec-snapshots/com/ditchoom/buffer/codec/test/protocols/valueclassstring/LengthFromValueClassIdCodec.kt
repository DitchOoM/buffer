package com.ditchoom.buffer.codec.test.protocols.valueclassstring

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
import com.ditchoom.buffer.writeText
import kotlin.Int

public object LengthFromValueClassIdCodec : Codec<LengthFromValueClassId>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(2.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: LengthFromValueClassId, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.exact(value.len.toInt().bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): LengthFromValueClassId {
    val __batch1 = buffer.readShort().toInt() and 0xFFFF
    val len: kotlin.UByte
    val flags: kotlin.Byte
    if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) {
      len = (__batch1 ushr 8 and 0xFF).toUByte()
      flags = (__batch1 and 0xFF).toByte()
    } else {
      len = (__batch1 and 0xFF).toUByte()
      flags = (__batch1 ushr 8 and 0xFF).toByte()
    }
    val payload = UserId(buffer.readText(len.toInt(), context.textPolicy()))
    return LengthFromValueClassId(len = len, flags = flags, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: LengthFromValueClassId,
    context: EncodeContext,
  ) {
    if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) {
      buffer.writeShort((((value.len.toInt() and 0xFF) shl 8) or (value.flags.toInt() and 0xFF)).toShort())
    } else {
      buffer.writeShort(((value.len.toInt() and 0xFF) or ((value.flags.toInt() and 0xFF) shl 8)).toShort())
    }
    buffer.writeText(value.payload.value, context.textPolicy())
  }

  override fun sizeHint(`value`: LengthFromValueClassId, context: EncodeContext): Int = 2 + value.payload.value.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    val len = stream.peekByte(baseOffset + __offset).toUByte()
    __offset += 1
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    val payloadBytes = len.toInt()
    if (payloadBytes < 0 || payloadBytes > Int.MAX_VALUE - __offset) {
      throw FrameTooLargeException(declaredBytes = if (payloadBytes < 0) payloadBytes.toLong() else __offset.toLong() + payloadBytes, maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += payloadBytes
    return FrameSize.declared(0, __offset.toLong())
  }
}
