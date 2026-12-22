package com.ditchoom.buffer.codec.test.protocols.packed

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int

public object WideTwinCodec : BoundedCodec<WideTwin>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(7.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WideTwin {
    val a = buffer.readInt()
    val b = buffer.readShort()
    val c = buffer.readByte()
    return WideTwin(a = a, b = b, c = c)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WideTwin,
    context: EncodeContext,
  ) {
    buffer.writeInt(value.a)
    buffer.writeShort(value.b)
    buffer.writeByte(value.c)
  }

  override fun sizeHint(`value`: WideTwin, context: EncodeContext): Int = 7

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 7L)
}
