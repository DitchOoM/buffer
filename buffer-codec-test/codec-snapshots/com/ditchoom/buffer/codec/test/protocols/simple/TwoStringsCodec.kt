package com.ditchoom.buffer.codec.test.protocols.simple

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DEFAULT_TEXT_POLICY
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int

public object TwoStringsCodec : Codec<TwoStrings> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): TwoStrings {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val firstPrefixRaw = buffer.readShort()
    val firstPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) firstPrefixRaw else swapBytes(firstPrefixRaw)).toUShort().toUInt()
    val firstLength = firstPrefix.toInt()
    val first = buffer.readText(firstLength, __textPolicy)
    val secondPrefixRaw = buffer.readShort()
    val secondPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) secondPrefixRaw else swapBytes(secondPrefixRaw)).toUShort().toUInt()
    val secondLength = secondPrefix.toInt()
    val second = buffer.readText(secondLength, __textPolicy)
    return TwoStrings(first = first, second = second)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: TwoStrings,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val firstSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val firstBodyStart = buffer.position()
    buffer.writeText(value.first, __textPolicy)
    val firstEndPosition = buffer.position()
    val firstByteCount = firstEndPosition - firstBodyStart
    if (firstByteCount > 65_535) {
      throw EncodeException(fieldPath = "TwoStrings.first", reason = """UTF-8 byte length ${firstByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(firstSizePosition)
    val firstPrefix = firstByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) firstPrefix.toShort() else swapBytes(firstPrefix.toShort()))
    buffer.position(firstEndPosition)
    val secondSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val secondBodyStart = buffer.position()
    buffer.writeText(value.second, __textPolicy)
    val secondEndPosition = buffer.position()
    val secondByteCount = secondEndPosition - secondBodyStart
    if (secondByteCount > 65_535) {
      throw EncodeException(fieldPath = "TwoStrings.second", reason = """UTF-8 byte length ${secondByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(secondSizePosition)
    val secondPrefix = secondByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) secondPrefix.toShort() else swapBytes(secondPrefix.toShort()))
    buffer.position(secondEndPosition)
  }

  override fun wireSize(`value`: TwoStrings, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: TwoStrings, context: EncodeContext): Int = 4 + value.first.length + value.second.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val firstPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val firstPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val firstPrefix = ((firstPrefixB0 shl 8) or firstPrefixB1).toUInt()
    if (firstPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + firstPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + firstPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val secondPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val secondPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val secondPrefix = ((secondPrefixB0 shl 8) or secondPrefixB1).toUInt()
    if (secondPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + secondPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + secondPrefix.toInt()
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
