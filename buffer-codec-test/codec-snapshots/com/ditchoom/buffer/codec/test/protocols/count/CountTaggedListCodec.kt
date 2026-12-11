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

public object CountTaggedListCodec : Codec<CountTaggedList> {
  override val wireSize: WireSize =
      UnsignedVarIntCodec.wireSize + CountTaggedEntryCodec.wireSize.repeatedAtLeast(0)

  override fun wireSize(`value`: CountTaggedList, context: EncodeContext): WireSize = WireSize.exact(UnsignedVarIntCodec.encodedLength(value.tags.size.toUInt()).bytes) + CountTaggedEntryCodec.wireSize.repeated(value.tags.size, value.tags.size)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountTaggedList {
    val __tagsCount = declaredFrameBytes((0).bytes, UnsignedVarIntCodec.decode(buffer, context).toLong())
    val tags = ArrayList<CountTaggedEntry>(__tagsCount.coerceIn(0, 1_024))
    repeat(__tagsCount) {
      tags += CountTaggedEntryCodec.decode(buffer, context)
    }
    return CountTaggedList(tags = tags)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountTaggedList,
    context: EncodeContext,
  ) {
    UnsignedVarIntCodec.encode(buffer, value.tags.size.toUInt(), context)
    for (__elem in value.tags) {
      CountTaggedEntryCodec.encode(buffer, __elem, context)
    }
  }

  override fun sizeHint(`value`: CountTaggedList, context: EncodeContext): Int {
    var __hint = 1
    for (__elem in value.tags) {
      __hint += CountTaggedEntryCodec.sizeHint(__elem, context)
    }
    return __hint
  }
}
