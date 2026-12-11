package com.ditchoom.buffer.codec.test.protocols.boundary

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
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object LpByteWrappedTailCodec : BoundedCodec<LpByteWrappedTail>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(1.bytes) + WrappedLabelCodec.wireSize

  override fun wireSize(`value`: LpByteWrappedTail, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + WrappedLabelCodec.wireSize(value.body, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): LpByteWrappedTail {
    val bodyPrefix = buffer.readUByte().toUInt()
    val bodyLength = bodyPrefix.toInt()
    if (bodyLength > buffer.remaining()) {
      throw RegionPastLimitException("LpByteWrappedTail.body", buffer.position(), (bodyLength).bytes, (buffer.remaining()).bytes)
    }
    val bodyOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + bodyLength)
    val body = try {
      WrappedLabelCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(bodyOuterLimit)
    }
    return LpByteWrappedTail(body = body)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: LpByteWrappedTail,
    context: EncodeContext,
  ) {
    val bodyWireSizeRange = WrappedLabelCodec.wireSize(value.body, context)
    if (bodyWireSizeRange.isExact) {
      val bodyWireSize = bodyWireSizeRange.min.inWholeBytes.toInt()
      val bodyByteCount = bodyWireSize
      if (bodyByteCount > 255) {
        throw EncodeException(fieldPath = "LpByteWrappedTail.body", reason = """encoded message byte length ${bodyByteCount} exceeds @LengthPrefixed(LengthPrefix.Byte) max 255""")
      }
      val bodyPrefix = bodyByteCount.toUInt()
      buffer.writeUByte((bodyPrefix and 0xFFu).toUByte())
      val bodyBodyStart = buffer.position()
      WrappedLabelCodec.encode(buffer, value.body, context)
      if (buffer.position() - bodyBodyStart != bodyByteCount) {
        throw EncodeException(fieldPath = "LpByteWrappedTail.body", reason = """wireBytes declared ${bodyByteCount} bytes but encode wrote ${buffer.position() - bodyBodyStart} — the codec's wireBytes and encode disagree""")
      }
    } else {
      val bodySizePosition = buffer.position()
      repeat(1) { buffer.writeUByte(0u) }
      val bodyBodyStart = buffer.position()
      WrappedLabelCodec.encode(buffer, value.body, context)
      val bodyEndPosition = buffer.position()
      val bodyPatchByteCount = bodyEndPosition - bodyBodyStart
      if (bodyPatchByteCount > 255) {
        throw EncodeException(fieldPath = "LpByteWrappedTail.body", reason = """encoded message byte length ${bodyPatchByteCount} exceeds @LengthPrefixed(LengthPrefix.Byte) max 255""")
      }
      buffer.position(bodySizePosition)
      val bodyPatchPrefix = bodyPatchByteCount.toUInt()
      buffer.writeUByte((bodyPatchPrefix and 0xFFu).toUByte())
      buffer.position(bodyEndPosition)
    }
  }

  override fun sizeHint(`value`: LpByteWrappedTail, context: EncodeContext): Int = 1 + WrappedLabelCodec.sizeHint(value.body, context)

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    val bodyPrefix = (stream.peekByte(baseOffset + __offset).toInt() and 0xFF).toUInt()
    if (bodyPrefix > (Int.MAX_VALUE - __offset - 1).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 1 + bodyPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 1 + bodyPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
