package com.ditchoom.buffer.codec.test.protocols.boundary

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

public object WithVidCodec : BoundedCodec<WithVid>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(4.bytes) + WireSize.atMost(65_535.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: WithVid, context: EncodeContext): WireSize = WireSize.exact(4.bytes) + WireSize.text(value.pad.length, Utf8.Strict) + WireSize.text(value.id.value.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WithVid {
    val padPrefixRaw = buffer.readShort()
    val padPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) padPrefixRaw else swapBytes(padPrefixRaw)).toUShort().toUInt()
    val padLength = padPrefix.toInt()
    val pad = buffer.readText(padLength, context.textPolicy())
    val idPrefixRaw = buffer.readShort()
    val idPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefixRaw else swapBytes(idPrefixRaw)).toUShort().toUInt()
    val idLength = idPrefix.toInt()
    val id = BoundaryVid(buffer.readText(idLength, context.textPolicy()))
    return WithVid(pad = pad, id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WithVid,
    context: EncodeContext,
  ) {
    val padSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val padBodyStart = buffer.position()
    buffer.writeText(value.pad, context.textPolicy())
    val padEndPosition = buffer.position()
    val padByteCount = padEndPosition - padBodyStart
    if (padByteCount > 65_535) {
      throw EncodeException(fieldPath = "WithVid.pad", reason = """UTF-8 byte length ${padByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(padSizePosition)
    val padPrefix = padByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) padPrefix.toShort() else swapBytes(padPrefix.toShort()))
    buffer.position(padEndPosition)
    val idSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val idBodyStart = buffer.position()
    buffer.writeText(value.id.value, context.textPolicy())
    val idEndPosition = buffer.position()
    val idByteCount = idEndPosition - idBodyStart
    if (idByteCount > 65_535) {
      throw EncodeException(fieldPath = "WithVid.id", reason = """UTF-8 byte length ${idByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(idSizePosition)
    val idPrefix = idByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefix.toShort() else swapBytes(idPrefix.toShort()))
    buffer.position(idEndPosition)
  }

  override fun sizeHint(`value`: WithVid, context: EncodeContext): Int = 4 + value.pad.length + value.id.value.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val padPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val padPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val padPrefix = ((padPrefixB0 shl 8) or padPrefixB1).toUInt()
    if (padPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + padPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + padPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val idPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val idPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val idPrefix = ((idPrefixB0 shl 8) or idPrefixB1).toUInt()
    if (idPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + idPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + idPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
