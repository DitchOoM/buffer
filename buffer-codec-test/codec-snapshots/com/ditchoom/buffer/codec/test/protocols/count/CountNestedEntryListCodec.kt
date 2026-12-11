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

public object CountNestedEntryListCodec : Codec<CountNestedEntryList> {
  override val wireSize: WireSize =
      UnsignedVarIntCodec.wireSize + CountNestedEntryCodec.wireSize.repeatedAtLeast(0)

  override fun wireSize(`value`: CountNestedEntryList, context: EncodeContext): WireSize = WireSize.exact(UnsignedVarIntCodec.encodedLength(value.entries.size.toUInt()).bytes) + CountNestedEntryCodec.wireSize.repeated(value.entries.size, value.entries.size)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountNestedEntryList {
    val __entriesCount = declaredFrameBytes((0).bytes, UnsignedVarIntCodec.decode(buffer, context).toLong())
    val entries = ArrayList<CountNestedEntry>(__entriesCount.coerceIn(0, 1_024))
    repeat(__entriesCount) {
      entries += CountNestedEntryCodec.decode(buffer, context)
    }
    return CountNestedEntryList(entries = entries)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountNestedEntryList,
    context: EncodeContext,
  ) {
    UnsignedVarIntCodec.encode(buffer, value.entries.size.toUInt(), context)
    for (__elem in value.entries) {
      CountNestedEntryCodec.encode(buffer, __elem, context)
    }
  }

  override fun sizeHint(`value`: CountNestedEntryList, context: EncodeContext): Int {
    var __hint = 1
    for (__elem in value.entries) {
      __hint += CountNestedEntryCodec.sizeHint(__elem, context)
    }
    return __hint
  }
}
