package com.ditchoom.buffer.codec.test.protocols.slice15a

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.RegionPastLimitException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryDataCodec
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object Slice15aLengthPrefixedPayloadCodec : Codec<Slice15aLengthPrefixedPayload>,
    FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Slice15aLengthPrefixedPayload {
    val dataPrefixRaw = buffer.readShort()
    val dataPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) dataPrefixRaw else swapBytes(dataPrefixRaw)).toUShort().toUInt()
    val dataLength = dataPrefix.toInt()
    if (dataLength > buffer.remaining()) {
      throw RegionPastLimitException("Slice15aLengthPrefixedPayload.data", buffer.position(), dataLength, buffer.remaining())
    }
    val __dataOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + dataLength)
    val data = try {
      BinaryDataCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(__dataOuterLimit)
    }
    return Slice15aLengthPrefixedPayload(data = data)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Slice15aLengthPrefixedPayload,
    context: EncodeContext,
  ) {
    val dataSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val dataBodyStart = buffer.position()
    BinaryDataCodec.encode(buffer, value.data, context)
    val dataEndPosition = buffer.position()
    val dataByteCount = dataEndPosition - dataBodyStart
    if (dataByteCount > 65_535) {
      throw EncodeException(fieldPath = "Slice15aLengthPrefixedPayload.data", reason = """encoded payload byte length ${dataByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(dataSizePosition)
    val dataPrefix = dataByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) dataPrefix.toShort() else swapBytes(dataPrefix.toShort()))
    buffer.position(dataEndPosition)
  }

  override fun wireSize(`value`: Slice15aLengthPrefixedPayload, context: EncodeContext): WireSize {
    val __dataSize = 2 + BinaryDataCodec.wireSize(value.data, context).fold(exact = { it }) { return WireSize.Unknown }
    return WireSize.exact(0 + __dataSize)
  }

  override fun sizeHint(`value`: Slice15aLengthPrefixedPayload, context: EncodeContext): Int = 2

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val dataPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val dataPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val dataPrefix = ((dataPrefixB0 shl 8) or dataPrefixB1).toUInt()
    if (dataPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + dataPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + dataPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
