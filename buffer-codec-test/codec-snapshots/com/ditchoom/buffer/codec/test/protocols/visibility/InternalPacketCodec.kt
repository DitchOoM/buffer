package com.ditchoom.buffer.codec.test.protocols.visibility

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

internal object InternalPacketCodec : Codec<InternalPacket> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): InternalPacket {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val id = buffer.readInt()
    val namePrefixRaw = buffer.readShort()
    val namePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) namePrefixRaw else swapBytes(namePrefixRaw)).toUShort().toUInt()
    val nameLength = namePrefix.toInt()
    val name = buffer.readText(nameLength, __textPolicy)
    return InternalPacket(id = id, name = name)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: InternalPacket,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    buffer.writeInt(value.id)
    val nameSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val nameBodyStart = buffer.position()
    buffer.writeText(value.name, __textPolicy)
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

  override fun wireSize(`value`: InternalPacket, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: InternalPacket, context: EncodeContext): Int = 6 + value.name.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 4) return PeekResult.NeedsMoreData
    __offset += 4
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val namePrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val namePrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val namePrefix = ((namePrefixB0 shl 8) or namePrefixB1).toUInt()
    if (namePrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + namePrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + namePrefix.toInt()
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
