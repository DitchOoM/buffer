package com.ditchoom.buffer.codec.test.protocols.valueclassstring

import com.ditchoom.buffer.ByteOrder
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
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object OptionalValueClassIdCodec : BoundedCodec<OptionalValueClassId>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + (WireSize.exact(2.bytes) + WireSize.atMost(65_535.bytes)).or(WireSize.exact(0.bytes))

  override fun wireSize(`value`: OptionalValueClassId, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + value.id.let { __present -> if (__present == null) WireSize.exact(0.bytes) else WireSize.exact(2.bytes) + WireSize.text(__present.value.length, Utf8.Strict) }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): OptionalValueClassId {
    val hasId = buffer.readByte() != 0.toByte()
    val id: UserId? = if (hasId) {
      val idPrefixRaw = buffer.readShort()
      val idPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefixRaw else swapBytes(idPrefixRaw)).toUShort().toUInt()
      val idLength = idPrefix.toInt()
      UserId(buffer.readText(idLength, context.textPolicy()))
    } else {
      null
    }
    return OptionalValueClassId(hasId = hasId, id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: OptionalValueClassId,
    context: EncodeContext,
  ) {
    buffer.writeByte(if (value.hasId) 1.toByte() else 0.toByte())
    if (value.hasId) {
      val idValue = value.id ?: throw EncodeException(fieldPath = "OptionalValueClassId.id", reason = "@When(\"hasId\") predicate is true but field is null")
      val idSizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val idBodyStart = buffer.position()
      buffer.writeText(idValue.value, context.textPolicy())
      val idEndPosition = buffer.position()
      val idByteCount = idEndPosition - idBodyStart
      if (idByteCount > 65_535) {
        throw EncodeException(fieldPath = "OptionalValueClassId.id", reason = """UTF-8 byte length ${idByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      buffer.position(idSizePosition)
      val idPrefix = idByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefix.toShort() else swapBytes(idPrefix.toShort()))
      buffer.position(idEndPosition)
    }
  }

  override fun sizeHint(`value`: OptionalValueClassId, context: EncodeContext): Int = 1

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    val hasId = stream.peekByte(baseOffset + __offset) != 0.toByte()
    __offset += 1
    if (hasId) {
      if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
      val idPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
      val idPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
      val idPrefix = ((idPrefixB0 shl 8) or idPrefixB1).toUInt()
      if (idPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
        throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + idPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
      }
      __offset += 2 + idPrefix.toInt()
    }
    return FrameSize.declared(0, __offset.toLong())
  }
}
