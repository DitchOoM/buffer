package com.ditchoom.buffer.codec.test.protocols.valueclassstring

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object LpByteValueClassIdCodec : BoundedCodec<LpByteValueClassId>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(1.bytes) + WireSize.atMost(255.bytes)

  override fun wireSize(`value`: LpByteValueClassId, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + WireSize.text(value.id.value.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): LpByteValueClassId {
    val idPrefix = buffer.readUByte().toUInt()
    val idLength = idPrefix.toInt()
    val id = UserId(buffer.readText(idLength, context.textPolicy()))
    return LpByteValueClassId(id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: LpByteValueClassId,
    context: EncodeContext,
  ) {
    val idSizePosition = buffer.position()
    repeat(1) { buffer.writeUByte(0u) }
    val idBodyStart = buffer.position()
    buffer.writeText(value.id.value, context.textPolicy())
    val idEndPosition = buffer.position()
    val idByteCount = idEndPosition - idBodyStart
    if (idByteCount > 255) {
      throw EncodeException(fieldPath = "LpByteValueClassId.id", reason = """UTF-8 byte length ${idByteCount} exceeds @LengthPrefixed(LengthPrefix.Byte) max 255""")
    }
    buffer.position(idSizePosition)
    val idPrefix = idByteCount.toUInt()
    buffer.writeUByte((idPrefix and 0xFFu).toUByte())
    buffer.position(idEndPosition)
  }

  override fun sizeHint(`value`: LpByteValueClassId, context: EncodeContext): Int = 1 + value.id.value.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    val idPrefix = (stream.peekByte(baseOffset + __offset).toInt() and 0xFF).toUInt()
    if (idPrefix > (Int.MAX_VALUE - __offset - 1).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 1 + idPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 1 + idPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
