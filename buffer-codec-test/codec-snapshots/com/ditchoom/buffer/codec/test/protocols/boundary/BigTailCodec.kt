package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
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

public object BigTailCodec : Codec<BigTail>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(6.bytes) + WireSize.atMost(65_535.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: BigTail, context: EncodeContext): WireSize = WireSize.exact(6.bytes) + WireSize.text(value.a.length, Utf8.Strict) + WireSize.text(value.b.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): BigTail {
    val aPrefixRaw = buffer.readShort()
    val aPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) aPrefixRaw else swapBytes(aPrefixRaw)).toUShort().toUInt()
    val aLength = aPrefix.toInt()
    val a = buffer.readText(aLength, context.textPolicy())
    val bPrefixRaw = buffer.readInt()
    val bPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) bPrefixRaw else swapBytes(bPrefixRaw)).toUInt()
    if (bPrefix > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = bPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val bLength = bPrefix.toInt()
    val b = buffer.readText(bLength, context.textPolicy())
    return BigTail(a = a, b = b)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: BigTail,
    context: EncodeContext,
  ) {
    val aSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val aBodyStart = buffer.position()
    buffer.writeText(value.a, context.textPolicy())
    val aEndPosition = buffer.position()
    val aByteCount = aEndPosition - aBodyStart
    if (aByteCount > 65_535) {
      throw EncodeException(fieldPath = "BigTail.a", reason = """UTF-8 byte length ${aByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(aSizePosition)
    val aPrefix = aByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) aPrefix.toShort() else swapBytes(aPrefix.toShort()))
    buffer.position(aEndPosition)
    val bSizePosition = buffer.position()
    repeat(4) { buffer.writeUByte(0u) }
    val bBodyStart = buffer.position()
    buffer.writeText(value.b, context.textPolicy())
    val bEndPosition = buffer.position()
    val bByteCount = bEndPosition - bBodyStart
    buffer.position(bSizePosition)
    val bPrefix = bByteCount.toUInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) bPrefix.toInt() else swapBytes(bPrefix.toInt()))
    buffer.position(bEndPosition)
  }

  override fun sizeHint(`value`: BigTail, context: EncodeContext): Int = 6 + value.a.length + value.b.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val aPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val aPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val aPrefix = ((aPrefixB0 shl 8) or aPrefixB1).toUInt()
    if (aPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + aPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + aPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    val bPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val bPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val bPrefixB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val bPrefixB3 = stream.peekByte(baseOffset + __offset + 3).toInt() and 0xFF
    val bPrefix = ((bPrefixB0 shl 24) or (bPrefixB1 shl 16) or (bPrefixB2 shl 8) or bPrefixB3).toUInt()
    if (bPrefix > (Int.MAX_VALUE - __offset - 4).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 4 + bPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 4 + bPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
