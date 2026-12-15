package com.ditchoom.buffer.codec.test.protocols.simple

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

public object BytePrefixedStringCodec : BoundedCodec<BytePrefixedString>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(1.bytes) + WireSize.atMost(255.bytes)

  override fun wireSize(`value`: BytePrefixedString, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + WireSize.text(value.name.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): BytePrefixedString {
    val namePrefix = buffer.readUByte().toUInt()
    val nameLength = namePrefix.toInt()
    val name = buffer.readText(nameLength, context.textPolicy())
    return BytePrefixedString(name = name)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: BytePrefixedString,
    context: EncodeContext,
  ) {
    val nameSizePosition = buffer.position()
    repeat(1) { buffer.writeUByte(0u) }
    val nameBodyStart = buffer.position()
    buffer.writeText(value.name, context.textPolicy())
    val nameEndPosition = buffer.position()
    val nameByteCount = nameEndPosition - nameBodyStart
    if (nameByteCount > 255) {
      throw EncodeException(fieldPath = "BytePrefixedString.name", reason = """UTF-8 byte length ${nameByteCount} exceeds @LengthPrefixed(LengthPrefix.Byte) max 255""")
    }
    buffer.position(nameSizePosition)
    val namePrefix = nameByteCount.toUInt()
    buffer.writeUByte((namePrefix and 0xFFu).toUByte())
    buffer.position(nameEndPosition)
  }

  override fun sizeHint(`value`: BytePrefixedString, context: EncodeContext): Int = 1 + value.name.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    val namePrefix = (stream.peekByte(baseOffset + __offset).toInt() and 0xFF).toUInt()
    if (namePrefix > (Int.MAX_VALUE - __offset - 1).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 1 + namePrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 1 + namePrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
