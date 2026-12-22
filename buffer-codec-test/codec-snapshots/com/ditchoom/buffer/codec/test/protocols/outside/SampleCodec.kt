package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int

public object SampleCodec : Encoder<Sample>, FrameDetector {
  public val wireSize: WireSize = WireSize.exact(6.bytes)

  public fun decode(
    buffer: ReadBuffer,
    context: DecodeContext,
    sensor: SensorId,
  ): Sample {
    val celsius = buffer.readFloat()
    val seconds = buffer.readShort()
    return Sample(celsius = celsius, seconds = seconds, sensor = sensor)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Sample,
    context: EncodeContext,
  ) {
    buffer.writeFloat(value.celsius)
    buffer.writeShort(value.seconds)
  }

  override fun sizeHint(`value`: Sample, context: EncodeContext): Int = 6

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 6L)
}
