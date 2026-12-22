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

public object WrappedTwinCodec : BoundedCodec<WrappedTwin>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(6.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WrappedTwin {
    val temperature = Celsius(buffer.readFloat())
    val sensor = buffer.readShort()
    return WrappedTwin(temperature = temperature, sensor = sensor)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WrappedTwin,
    context: EncodeContext,
  ) {
    buffer.writeFloat(value.temperature.degrees)
    buffer.writeShort(value.sensor)
  }

  override fun sizeHint(`value`: WrappedTwin, context: EncodeContext): Int = 6

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 6L)
}
