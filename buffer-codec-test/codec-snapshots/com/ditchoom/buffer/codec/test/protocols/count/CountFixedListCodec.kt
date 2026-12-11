package com.ditchoom.buffer.codec.test.protocols.count

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.UnsignedVarIntCodec
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object CountFixedListCodec : Codec<CountFixedList> {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + UnsignedVarIntCodec.wireSize + CountPointCodec.wireSize.repeatedAtLeast(0)

  override fun wireSize(`value`: CountFixedList, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + WireSize.exact(UnsignedVarIntCodec.encodedLength(value.points.size.toUInt()).bytes) + CountPointCodec.wireSize.repeated(value.points.size, value.points.size)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountFixedList {
    val id = buffer.readUByte()
    val __pointsCount = declaredFrameBytes((0).bytes, UnsignedVarIntCodec.decode(buffer, context).toLong())
    val points = ArrayList<CountPoint>(__pointsCount.coerceIn(0, 1_024))
    repeat(__pointsCount) {
      points += CountPointCodec.decode(buffer, context)
    }
    return CountFixedList(id = id, points = points)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountFixedList,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.id)
    UnsignedVarIntCodec.encode(buffer, value.points.size.toUInt(), context)
    for (__elem in value.points) {
      CountPointCodec.encode(buffer, __elem, context)
    }
  }

  override fun sizeHint(`value`: CountFixedList, context: EncodeContext): Int {
    var __hint = 2
    for (__elem in value.points) {
      __hint += CountPointCodec.sizeHint(__elem, context)
    }
    return __hint
  }
}
