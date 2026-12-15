package com.ditchoom.buffer.codec.test.protocols.count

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

public object CountTaggedEntryCodec : BoundedCodec<CountTaggedEntry>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(2.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: CountTaggedEntry, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.text(value.tag.value.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountTaggedEntry {
    val tagPrefixRaw = buffer.readShort()
    val tagPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) tagPrefixRaw else swapBytes(tagPrefixRaw)).toUShort().toUInt()
    val tagLength = tagPrefix.toInt()
    val tag = CountTag(buffer.readText(tagLength, context.textPolicy()))
    return CountTaggedEntry(tag = tag)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountTaggedEntry,
    context: EncodeContext,
  ) {
    val tagSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val tagBodyStart = buffer.position()
    buffer.writeText(value.tag.value, context.textPolicy())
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

  override fun sizeHint(`value`: CountTaggedEntry, context: EncodeContext): Int = 2 + value.tag.value.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val tagPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val tagPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val tagPrefix = ((tagPrefixB0 shl 8) or tagPrefixB1).toUInt()
    if (tagPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + tagPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + tagPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
