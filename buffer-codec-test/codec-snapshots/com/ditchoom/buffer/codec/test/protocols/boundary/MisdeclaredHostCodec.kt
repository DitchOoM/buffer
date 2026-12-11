package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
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

public object MisdeclaredHostCodec : Codec<MisdeclaredHost>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(3.bytes) + MisdeclaredInnerCodec.wireSize

  override fun wireSize(`value`: MisdeclaredHost, context: EncodeContext): WireSize = WireSize.exact(3.bytes) + MisdeclaredInnerCodec.wireSize(value.inner, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MisdeclaredHost {
    val kind = buffer.readByte()
    val innerPrefixRaw = buffer.readShort()
    val innerPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) innerPrefixRaw else swapBytes(innerPrefixRaw)).toUShort().toUInt()
    val innerLength = innerPrefix.toInt()
    if (innerLength > buffer.remaining()) {
      throw RegionPastLimitException("MisdeclaredHost.inner", buffer.position(), (innerLength).bytes, (buffer.remaining()).bytes)
    }
    val innerOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + innerLength)
    val inner = try {
      MisdeclaredInnerCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(innerOuterLimit)
    }
    return MisdeclaredHost(kind = kind, inner = inner)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MisdeclaredHost,
    context: EncodeContext,
  ) {
    buffer.writeByte(value.kind)
    val innerWireSizeRange = MisdeclaredInnerCodec.wireSize(value.inner, context)
    if (innerWireSizeRange.isExact) {
      val innerWireSize = innerWireSizeRange.min.inWholeBytes.toInt()
      val innerByteCount = innerWireSize
      if (innerByteCount > 65_535) {
        throw EncodeException(fieldPath = "MisdeclaredHost.inner", reason = """encoded message byte length ${innerByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      val innerPrefix = innerByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) innerPrefix.toShort() else swapBytes(innerPrefix.toShort()))
      val innerBodyStart = buffer.position()
      MisdeclaredInnerCodec.encode(buffer, value.inner, context)
      if (buffer.position() - innerBodyStart != innerByteCount) {
        throw EncodeException(fieldPath = "MisdeclaredHost.inner", reason = """wireBytes declared ${innerByteCount} bytes but encode wrote ${buffer.position() - innerBodyStart} — the codec's wireBytes and encode disagree""")
      }
    } else {
      val innerSizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val innerBodyStart = buffer.position()
      MisdeclaredInnerCodec.encode(buffer, value.inner, context)
      val innerEndPosition = buffer.position()
      val innerPatchByteCount = innerEndPosition - innerBodyStart
      if (innerPatchByteCount > 65_535) {
        throw EncodeException(fieldPath = "MisdeclaredHost.inner", reason = """encoded message byte length ${innerPatchByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      buffer.position(innerSizePosition)
      val innerPatchPrefix = innerPatchByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) innerPatchPrefix.toShort() else swapBytes(innerPatchPrefix.toShort()))
      buffer.position(innerEndPosition)
    }
  }

  override fun sizeHint(`value`: MisdeclaredHost, context: EncodeContext): Int = 3 + MisdeclaredInnerCodec.sizeHint(value.inner, context)

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val innerPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val innerPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val innerPrefix = ((innerPrefixB0 shl 8) or innerPrefixB1).toUInt()
    if (innerPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + innerPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + innerPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
