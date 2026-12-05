package com.ditchoom.buffer.codec.test.protocols.lengthprefixedusecodec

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

public object StringTaggedPropertyCodec : Codec<StringTaggedProperty> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): StringTaggedProperty {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val tagPrefixRaw = buffer.readShort()
    val tagPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) tagPrefixRaw else swapBytes(tagPrefixRaw)).toUShort().toUInt()
    val tagLength = tagPrefix.toInt()
    val tag = buffer.readText(tagLength, __textPolicy)
    val value = buffer.readUByte()
    return StringTaggedProperty(tag = tag, value = value)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: StringTaggedProperty,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val tagSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val tagBodyStart = buffer.position()
    buffer.writeText(value.tag, __textPolicy)
    val tagEndPosition = buffer.position()
    val tagByteCount = tagEndPosition - tagBodyStart
    if (tagByteCount > 65_535) {
      throw EncodeException(fieldPath = "StringTaggedProperty.tag", reason = """UTF-8 byte length ${tagByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(tagSizePosition)
    val tagPrefix = tagByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) tagPrefix.toShort() else swapBytes(tagPrefix.toShort()))
    buffer.position(tagEndPosition)
    buffer.writeUByte(value.value)
  }

  override fun wireSize(`value`: StringTaggedProperty, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: StringTaggedProperty, context: EncodeContext): Int = 3 + value.tag.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val tagPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val tagPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val tagPrefix = ((tagPrefixB0 shl 8) or tagPrefixB1).toUInt()
    if (tagPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + tagPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + tagPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 1) return PeekResult.NeedsMoreData
    __offset += 1
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
