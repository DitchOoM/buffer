package com.ditchoom.buffer.codec.test.protocols.tls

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
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object TlsRecordCodec : Codec<TlsRecord>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(5.bytes) + TlsHandshakeCodec.wireSize

  override fun wireSize(`value`: TlsRecord, context: EncodeContext): WireSize = WireSize.exact(5.bytes) + TlsHandshakeCodec.wireSize(value.fragment, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): TlsRecord {
    val contentType = buffer.readUByte()
    val legacyRecordVersionRaw = buffer.readShort()
    val legacyRecordVersion = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) legacyRecordVersionRaw else swapBytes(legacyRecordVersionRaw)).toUShort()
    val fragmentPrefixRaw = buffer.readShort()
    val fragmentPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) fragmentPrefixRaw else swapBytes(fragmentPrefixRaw)).toUShort().toUInt()
    val fragmentLength = fragmentPrefix.toInt()
    if (fragmentLength > buffer.remaining()) {
      throw RegionPastLimitException("TlsRecord.fragment", buffer.position(), (fragmentLength).bytes, (buffer.remaining()).bytes)
    }
    val fragmentOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + fragmentLength)
    val fragment = try {
      TlsHandshakeCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(fragmentOuterLimit)
    }
    return TlsRecord(contentType = contentType, legacyRecordVersion = legacyRecordVersion, fragment = fragment)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: TlsRecord,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.contentType)
    val legacyRecordVersionRaw = value.legacyRecordVersion.toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) legacyRecordVersionRaw else swapBytes(legacyRecordVersionRaw))
    val fragmentWireSizeRange = TlsHandshakeCodec.wireSize(value.fragment, context)
    if (fragmentWireSizeRange.isExact) {
      val fragmentWireSize = fragmentWireSizeRange.min.inWholeBytes.toInt()
      val fragmentByteCount = fragmentWireSize
      if (fragmentByteCount > 65_535) {
        throw EncodeException(fieldPath = "TlsRecord.fragment", reason = """encoded message byte length ${fragmentByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      val fragmentPrefix = fragmentByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) fragmentPrefix.toShort() else swapBytes(fragmentPrefix.toShort()))
      val fragmentBodyStart = buffer.position()
      TlsHandshakeCodec.encode(buffer, value.fragment, context)
      if (buffer.position() - fragmentBodyStart != fragmentByteCount) {
        throw EncodeException(fieldPath = "TlsRecord.fragment", reason = """wireBytes declared ${fragmentByteCount} bytes but encode wrote ${buffer.position() - fragmentBodyStart} — the codec's wireBytes and encode disagree""")
      }
    } else {
      val fragmentSizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val fragmentBodyStart = buffer.position()
      TlsHandshakeCodec.encode(buffer, value.fragment, context)
      val fragmentEndPosition = buffer.position()
      val fragmentPatchByteCount = fragmentEndPosition - fragmentBodyStart
      if (fragmentPatchByteCount > 65_535) {
        throw EncodeException(fieldPath = "TlsRecord.fragment", reason = """encoded message byte length ${fragmentPatchByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      buffer.position(fragmentSizePosition)
      val fragmentPatchPrefix = fragmentPatchByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) fragmentPatchPrefix.toShort() else swapBytes(fragmentPatchPrefix.toShort()))
      buffer.position(fragmentEndPosition)
    }
  }

  override fun sizeHint(`value`: TlsRecord, context: EncodeContext): Int = 5 + TlsHandshakeCodec.sizeHint(value.fragment, context)

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    __offset += 2
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val fragmentPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val fragmentPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val fragmentPrefix = ((fragmentPrefixB0 shl 8) or fragmentPrefixB1).toUInt()
    if (fragmentPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + fragmentPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + fragmentPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
