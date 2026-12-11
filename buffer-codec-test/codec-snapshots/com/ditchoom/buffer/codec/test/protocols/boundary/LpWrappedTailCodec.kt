package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.RegionPastLimitException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object LpWrappedTailCodec : BoundedCodec<LpWrappedTail>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(3.bytes) + WrappedLabelCodec.wireSize

  override fun wireSize(`value`: LpWrappedTail, context: EncodeContext): WireSize = WireSize.exact(3.bytes) + WrappedLabelCodec.wireSize(value.body, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): LpWrappedTail {
    val kind = buffer.readByte()
    val bodyPrefixRaw = buffer.readShort()
    val bodyPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) bodyPrefixRaw else swapBytes(bodyPrefixRaw)).toUShort().toUInt()
    val bodyLength = bodyPrefix.toInt()
    if (bodyLength > buffer.remaining()) {
      throw RegionPastLimitException("LpWrappedTail.body", buffer.position(), (bodyLength).bytes, (buffer.remaining()).bytes)
    }
    val bodyOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + bodyLength)
    val body = try {
      WrappedLabelCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(bodyOuterLimit)
    }
    return LpWrappedTail(kind = kind, body = body)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: LpWrappedTail,
    context: EncodeContext,
  ) {
    buffer.writeByte(value.kind)
    val bodyWireSizeRange = WrappedLabelCodec.wireSize(value.body, context)
    if (bodyWireSizeRange.isExact) {
      val bodyWireSize = bodyWireSizeRange.min.inWholeBytes.toInt()
      val bodyByteCount = bodyWireSize
      if (bodyByteCount > 65_535) {
        throw EncodeException(fieldPath = "LpWrappedTail.body", reason = """encoded message byte length ${bodyByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      val bodyPrefix = bodyByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) bodyPrefix.toShort() else swapBytes(bodyPrefix.toShort()))
      val bodyBodyStart = buffer.position()
      WrappedLabelCodec.encode(buffer, value.body, context)
      if (buffer.position() - bodyBodyStart != bodyByteCount) {
        throw EncodeException(fieldPath = "LpWrappedTail.body", reason = """wireBytes declared ${bodyByteCount} bytes but encode wrote ${buffer.position() - bodyBodyStart} — the codec's wireBytes and encode disagree""")
      }
    } else {
      val bodySizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val bodyBodyStart = buffer.position()
      WrappedLabelCodec.encode(buffer, value.body, context)
      val bodyEndPosition = buffer.position()
      val bodyPatchByteCount = bodyEndPosition - bodyBodyStart
      if (bodyPatchByteCount > 65_535) {
        throw EncodeException(fieldPath = "LpWrappedTail.body", reason = """encoded message byte length ${bodyPatchByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      buffer.position(bodySizePosition)
      val bodyPatchPrefix = bodyPatchByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) bodyPatchPrefix.toShort() else swapBytes(bodyPatchPrefix.toShort()))
      buffer.position(bodyEndPosition)
    }
  }

  override fun sizeHint(`value`: LpWrappedTail, context: EncodeContext): Int = 3 + WrappedLabelCodec.sizeHint(value.body, context)

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val bodyPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val bodyPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val bodyPrefix = ((bodyPrefixB0 shl 8) or bodyPrefixB1).toUInt()
    if (bodyPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + bodyPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + bodyPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
