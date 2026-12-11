package com.ditchoom.buffer.codec.test.protocols.count

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import kotlin.Int

public object CountNestedEntryCodec : BoundedCodec<CountNestedEntry> {
  override val wireSize: WireSize = CountInnerFixedCodec.wireSize

  override fun wireSize(`value`: CountNestedEntry, context: EncodeContext): WireSize = CountInnerFixedCodec.wireSize(value.inner, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountNestedEntry {
    val inner = CountInnerFixedCodec.decode(buffer, context)
    return CountNestedEntry(inner = inner)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountNestedEntry,
    context: EncodeContext,
  ) {
    CountInnerFixedCodec.encode(buffer, value.inner, context)
  }

  override fun sizeHint(`value`: CountNestedEntry, context: EncodeContext): Int = 0 + CountInnerFixedCodec.sizeHint(value.inner, context)
}
