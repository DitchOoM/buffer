package com.ditchoom.buffer.codec.test.protocols.count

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

public object CountTaggedEntryCodec : Codec<CountTaggedEntry> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountTaggedEntry {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val tagPrefixRaw = buffer.readShort()
    val tagPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) tagPrefixRaw else swapBytes(tagPrefixRaw)).toUShort().toUInt()
    val tagLength = tagPrefix.toInt()
    val tag = CountTag(buffer.readText(tagLength, __textPolicy))
    return CountTaggedEntry(tag = tag)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountTaggedEntry,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val tagSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val tagBodyStart = buffer.position()
    buffer.writeText(value.tag.value, __textPolicy)
    val tagEndPosition = buffer.position()
    val tagByteCount = tagEndPosition - tagBodyStart
    if (tagByteCount > 65_535) {
      throw EncodeException(fieldPath = "CountTaggedEntry.tag", reason = """UTF-8 byte length ${tagByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(tagSizePosition)
    val tagPrefix = tagByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) tagPrefix.toShort() else swapBytes(tagPrefix.toShort()))
    buffer.position(tagEndPosition)
  }

  override fun wireSize(`value`: CountTaggedEntry, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: CountTaggedEntry, context: EncodeContext): Int = 2 + value.tag.value.length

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
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
