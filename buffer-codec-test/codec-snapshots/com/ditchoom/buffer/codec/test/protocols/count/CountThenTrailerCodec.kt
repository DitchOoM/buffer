package com.ditchoom.buffer.codec.test.protocols.count

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.UnsignedVarIntCodec
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.swapBytes
import kotlin.Int

public object CountThenTrailerCodec : Codec<CountThenTrailer> {
  override val wireSize: WireSize =
      WireSize.exact(4.bytes) + UnsignedVarIntCodec.wireSize + CountPointCodec.wireSize.repeatedAtLeast(0)

  override fun wireSize(`value`: CountThenTrailer, context: EncodeContext): WireSize = WireSize.exact(4.bytes) + WireSize.exact(UnsignedVarIntCodec.encodedLength(value.points.size.toUInt()).bytes) + CountPointCodec.wireSize.repeated(value.points.size, value.points.size)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountThenTrailer {
    val __pointsCount = declaredFrameBytes((0).bytes, UnsignedVarIntCodec.decode(buffer, context).toLong())
    val points = ArrayList<CountPoint>(__pointsCount.coerceIn(0, 1_024))
    repeat(__pointsCount) {
      points += CountPointCodec.decode(buffer, context)
    }
    val trailerRaw = buffer.readInt()
    val trailer = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) trailerRaw else swapBytes(trailerRaw)).toUInt()
    return CountThenTrailer(points = points, trailer = trailer)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountThenTrailer,
    context: EncodeContext,
  ) {
    UnsignedVarIntCodec.encode(buffer, value.points.size.toUInt(), context)
    for (__elem in value.points) {
      CountPointCodec.encode(buffer, __elem, context)
    }
    val trailerRaw = value.trailer.toInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) trailerRaw else swapBytes(trailerRaw))
  }

  override fun sizeHint(`value`: CountThenTrailer, context: EncodeContext): Int {
    var __hint = 5
    for (__elem in value.points) {
      __hint += CountPointCodec.sizeHint(__elem, context)
    }
    return __hint
  }
}
