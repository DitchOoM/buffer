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

public object CountSealedEntryListCodec : Codec<CountSealedEntryList> {
  override val wireSize: WireSize =
      UnsignedVarIntCodec.wireSize + CountSealedEntryCodec.wireSize.repeatedAtLeast(0)

  override fun wireSize(`value`: CountSealedEntryList, context: EncodeContext): WireSize = WireSize.exact(UnsignedVarIntCodec.encodedLength(value.entries.size.toUInt()).bytes) + CountSealedEntryCodec.wireSize.repeated(value.entries.size, value.entries.size)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountSealedEntryList {
    val __entriesCount = declaredFrameBytes((0).bytes, UnsignedVarIntCodec.decode(buffer, context).toLong())
    val entries = ArrayList<CountSealedEntry>(__entriesCount.coerceIn(0, 1_024))
    repeat(__entriesCount) {
      entries += CountSealedEntryCodec.decode(buffer, context)
    }
    return CountSealedEntryList(entries = entries)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountSealedEntryList,
    context: EncodeContext,
  ) {
    UnsignedVarIntCodec.encode(buffer, value.entries.size.toUInt(), context)
    for (__elem in value.entries) {
      CountSealedEntryCodec.encode(buffer, __elem, context)
    }
  }

  override fun sizeHint(`value`: CountSealedEntryList, context: EncodeContext): Int {
    var __hint = 1
    for (__elem in value.entries) {
      __hint += CountSealedEntryCodec.sizeHint(__elem, context)
    }
    return __hint
  }
}
