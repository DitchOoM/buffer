package com.ditchoom.buffer.codec.test.protocols.simple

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

public object IntPrefixedStringCodec : Codec<IntPrefixedString>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(4.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: IntPrefixedString, context: EncodeContext): WireSize = WireSize.exact(4.bytes) + WireSize.text(value.name.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): IntPrefixedString {
    val namePrefixRaw = buffer.readInt()
    val namePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) namePrefixRaw else swapBytes(namePrefixRaw)).toUInt()
    if (namePrefix > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = namePrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val nameLength = namePrefix.toInt()
    val name = buffer.readText(nameLength, context.textPolicy())
    return IntPrefixedString(name = name)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: IntPrefixedString,
    context: EncodeContext,
  ) {
    val nameSizePosition = buffer.position()
    repeat(4) { buffer.writeUByte(0u) }
    val nameBodyStart = buffer.position()
    buffer.writeText(value.name, context.textPolicy())
    val nameEndPosition = buffer.position()
    val nameByteCount = nameEndPosition - nameBodyStart
    buffer.position(nameSizePosition)
    val namePrefix = nameByteCount.toUInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) namePrefix.toInt() else swapBytes(namePrefix.toInt()))
    buffer.position(nameEndPosition)
  }

  override fun sizeHint(`value`: IntPrefixedString, context: EncodeContext): Int = 4 + value.name.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    val namePrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val namePrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val namePrefixB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val namePrefixB3 = stream.peekByte(baseOffset + __offset + 3).toInt() and 0xFF
    val namePrefix = ((namePrefixB0 shl 24) or (namePrefixB1 shl 16) or (namePrefixB2 shl 8) or namePrefixB3).toUInt()
    if (namePrefix > (Int.MAX_VALUE - __offset - 4).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 4 + namePrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 4 + namePrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
