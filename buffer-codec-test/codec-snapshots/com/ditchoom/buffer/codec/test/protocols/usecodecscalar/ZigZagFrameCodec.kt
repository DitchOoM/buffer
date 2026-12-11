package com.ditchoom.buffer.codec.test.protocols.usecodecscalar

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import kotlin.Int

public object ZigZagFrameCodec : Codec<ZigZagFrame> {
  override val wireSize: WireSize = WireSize.exact(4.bytes) + ZigZagUIntCodec.wireSize

  override fun wireSize(`value`: ZigZagFrame, context: EncodeContext): WireSize = WireSize.exact(4.bytes) + ZigZagUIntCodec.wireSize(value.value, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): ZigZagFrame {
    val id = buffer.readInt()
    val value = ZigZagUIntCodec.decode(buffer, context)
    return ZigZagFrame(id = id, value = value)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: ZigZagFrame,
    context: EncodeContext,
  ) {
    buffer.writeInt(value.id)
    ZigZagUIntCodec.encode(buffer, value.value, context)
  }

  override fun sizeHint(`value`: ZigZagFrame, context: EncodeContext): Int = 4
}
