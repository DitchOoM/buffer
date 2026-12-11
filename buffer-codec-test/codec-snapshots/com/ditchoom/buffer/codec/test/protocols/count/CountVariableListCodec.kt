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
import kotlin.Int

public object CountVariableListCodec : Codec<CountVariableList> {
  override val wireSize: WireSize =
      UnsignedVarIntCodec.wireSize + CountNamedCodec.wireSize.repeatedAtLeast(0)

  override fun wireSize(`value`: CountVariableList, context: EncodeContext): WireSize = WireSize.exact(UnsignedVarIntCodec.encodedLength(value.names.size.toUInt()).bytes) + CountNamedCodec.wireSize.repeated(value.names.size, value.names.size)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountVariableList {
    val __namesCount = declaredFrameBytes((0).bytes, UnsignedVarIntCodec.decode(buffer, context).toLong())
    val names = ArrayList<CountNamed>(__namesCount.coerceIn(0, 1_024))
    repeat(__namesCount) {
      names += CountNamedCodec.decode(buffer, context)
    }
    return CountVariableList(names = names)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountVariableList,
    context: EncodeContext,
  ) {
    UnsignedVarIntCodec.encode(buffer, value.names.size.toUInt(), context)
    for (__elem in value.names) {
      CountNamedCodec.encode(buffer, __elem, context)
    }
  }

  override fun sizeHint(`value`: CountVariableList, context: EncodeContext): Int {
    var __hint = 1
    for (__elem in value.names) {
      __hint += CountNamedCodec.sizeHint(__elem, context)
    }
    return __hint
  }
}
