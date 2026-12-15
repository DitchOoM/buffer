package com.ditchoom.buffer.codec.test.protocols.valueclassstring

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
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
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object LpIntValueClassIdCodec : Codec<LpIntValueClassId>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(4.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: LpIntValueClassId, context: EncodeContext): WireSize = WireSize.exact(4.bytes) + WireSize.text(value.id.hex.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): LpIntValueClassId {
    val idPrefixRaw = buffer.readInt()
    val idPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefixRaw else swapBytes(idPrefixRaw)).toUInt()
    if (idPrefix > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = idPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val idLength = idPrefix.toInt()
    val id = TraceId(buffer.readText(idLength, context.textPolicy()))
    return LpIntValueClassId(id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: LpIntValueClassId,
    context: EncodeContext,
  ) {
    val idSizePosition = buffer.position()
    repeat(4) { buffer.writeUByte(0u) }
    val idBodyStart = buffer.position()
    buffer.writeText(value.id.hex, context.textPolicy())
    val idEndPosition = buffer.position()
    val idByteCount = idEndPosition - idBodyStart
    buffer.position(idSizePosition)
    val idPrefix = idByteCount.toUInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefix.toInt() else swapBytes(idPrefix.toInt()))
    buffer.position(idEndPosition)
  }

  override fun sizeHint(`value`: LpIntValueClassId, context: EncodeContext): Int = 4 + value.id.hex.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    val idPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val idPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val idPrefixB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val idPrefixB3 = stream.peekByte(baseOffset + __offset + 3).toInt() and 0xFF
    val idPrefix = ((idPrefixB0 shl 24) or (idPrefixB1 shl 16) or (idPrefixB2 shl 8) or idPrefixB3).toUInt()
    if (idPrefix > (Int.MAX_VALUE - __offset - 4).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 4 + idPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 4 + idPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
