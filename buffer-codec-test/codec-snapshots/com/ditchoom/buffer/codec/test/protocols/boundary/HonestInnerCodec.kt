package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import kotlin.Int

public object HonestInnerCodec : Codec<HonestInner> {
  override val wireSize: WireSize = HonestSizeCodec.wireSize

  override fun wireSize(`value`: HonestInner, context: EncodeContext): WireSize = HonestSizeCodec.wireSize(value.v, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): HonestInner {
    val v = HonestSizeCodec.decode(buffer, context)
    return HonestInner(v = v)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: HonestInner,
    context: EncodeContext,
  ) {
    HonestSizeCodec.encode(buffer, value.v, context)
  }

  override fun sizeHint(`value`: HonestInner, context: EncodeContext): Int = 0
}
