package com.ditchoom.buffer.codec.test.protocols.visibility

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

internal object InternalPacketCodec : BoundedCodec<InternalPacket>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(6.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: InternalPacket, context: EncodeContext): WireSize = WireSize.exact(6.bytes) + WireSize.text(value.name.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): InternalPacket {
    val id = buffer.readInt()
    val namePrefixRaw = buffer.readShort()
    val namePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) namePrefixRaw else swapBytes(namePrefixRaw)).toUShort().toUInt()
    val nameLength = namePrefix.toInt()
    val name = buffer.readText(nameLength, context.textPolicy())
    return InternalPacket(id = id, name = name)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: InternalPacket,
    context: EncodeContext,
  ) {
    buffer.writeInt(value.id)
    val nameSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val nameBodyStart = buffer.position()
    buffer.writeText(value.name, context.textPolicy())
    val nameEndPosition = buffer.position()
    val nameByteCount = nameEndPosition - nameBodyStart
    if (nameByteCount > 65_535) {
      throw EncodeException(fieldPath = "InternalPacket.name", reason = """UTF-8 byte length ${nameByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(nameSizePosition)
    val namePrefix = nameByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) namePrefix.toShort() else swapBytes(namePrefix.toShort()))
    buffer.position(nameEndPosition)
  }

  override fun sizeHint(`value`: InternalPacket, context: EncodeContext): Int = 6 + value.name.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    __offset += 4
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val namePrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val namePrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val namePrefix = ((namePrefixB0 shl 8) or namePrefixB1).toUInt()
    if (namePrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + namePrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + namePrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
