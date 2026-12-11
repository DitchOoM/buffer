package com.ditchoom.buffer.codec.test.protocols.riff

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

public object WavFmtChunkCodec : BoundedCodec<WavFmtChunk>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(8.bytes) + WavFmtBodyCodec.wireSize

  override fun wireSize(`value`: WavFmtChunk, context: EncodeContext): WireSize = WireSize.exact(8.bytes) + WavFmtBodyCodec.wireSize(value.body, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WavFmtChunk {
    val fourCCRaw = buffer.readInt()
    val fourCC = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) fourCCRaw else swapBytes(fourCCRaw)).toUInt()
    val bodyPrefixRaw = buffer.readInt()
    val bodyPrefix = (if (buffer.byteOrder == ByteOrder.LITTLE_ENDIAN) bodyPrefixRaw else swapBytes(bodyPrefixRaw)).toUInt()
    if (bodyPrefix > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = bodyPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val bodyLength = bodyPrefix.toInt()
    if (bodyLength > buffer.remaining()) {
      throw RegionPastLimitException("WavFmtChunk.body", buffer.position(), (bodyLength).bytes, (buffer.remaining()).bytes)
    }
    val bodyOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + bodyLength)
    val body = try {
      WavFmtBodyCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(bodyOuterLimit)
    }
    return WavFmtChunk(fourCC = fourCC, body = body)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WavFmtChunk,
    context: EncodeContext,
  ) {
    val fourCCRaw = value.fourCC.toInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) fourCCRaw else swapBytes(fourCCRaw))
    val bodyWireSizeRange = WavFmtBodyCodec.wireSize(value.body, context)
    if (bodyWireSizeRange.isExact) {
      val bodyWireSize = bodyWireSizeRange.min.inWholeBytes.toInt()
      val bodyByteCount = bodyWireSize
      val bodyPrefix = bodyByteCount.toUInt()
      buffer.writeInt(if (buffer.byteOrder == ByteOrder.LITTLE_ENDIAN) bodyPrefix.toInt() else swapBytes(bodyPrefix.toInt()))
      val bodyBodyStart = buffer.position()
      WavFmtBodyCodec.encode(buffer, value.body, context)
      if (buffer.position() - bodyBodyStart != bodyByteCount) {
        throw EncodeException(fieldPath = "WavFmtChunk.body", reason = """wireBytes declared ${bodyByteCount} bytes but encode wrote ${buffer.position() - bodyBodyStart} — the codec's wireBytes and encode disagree""")
      }
    } else {
      val bodySizePosition = buffer.position()
      repeat(4) { buffer.writeUByte(0u) }
      val bodyBodyStart = buffer.position()
      WavFmtBodyCodec.encode(buffer, value.body, context)
      val bodyEndPosition = buffer.position()
      val bodyPatchByteCount = bodyEndPosition - bodyBodyStart
      buffer.position(bodySizePosition)
      val bodyPatchPrefix = bodyPatchByteCount.toUInt()
      buffer.writeInt(if (buffer.byteOrder == ByteOrder.LITTLE_ENDIAN) bodyPatchPrefix.toInt() else swapBytes(bodyPatchPrefix.toInt()))
      buffer.position(bodyEndPosition)
    }
  }

  override fun sizeHint(`value`: WavFmtChunk, context: EncodeContext): Int = 8 + WavFmtBodyCodec.sizeHint(value.body, context)

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    __offset += 4
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    val bodyPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val bodyPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val bodyPrefixB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val bodyPrefixB3 = stream.peekByte(baseOffset + __offset + 3).toInt() and 0xFF
    val bodyPrefix = (bodyPrefixB0 or (bodyPrefixB1 shl 8) or (bodyPrefixB2 shl 16) or (bodyPrefixB3 shl 24)).toUInt()
    if (bodyPrefix > (Int.MAX_VALUE - __offset - 4).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 4 + bodyPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 4 + bodyPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
