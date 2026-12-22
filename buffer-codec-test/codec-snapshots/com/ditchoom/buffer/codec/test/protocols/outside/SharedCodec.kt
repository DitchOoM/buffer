package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object SharedCodec : Encoder<Shared> {
  public val wireSize: WireSize = WireSize.exact(1.bytes) + SampleCodec.wireSize

  override fun wireSize(`value`: Shared, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + SampleCodec.wireSize(value.sample, context)

  public fun decode(
    buffer: ReadBuffer,
    context: DecodeContext,
    sensor: SensorId,
  ): Shared {
    val sample = SampleCodec.decode(buffer, context, sensor)
    val tail = buffer.readUByte()
    return Shared(sample = sample, tail = tail, sensor = sensor)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Shared,
    context: EncodeContext,
  ) {
    SampleCodec.encode(buffer, value.sample, context)
    buffer.writeUByte(value.tail)
  }

  override fun sizeHint(`value`: Shared, context: EncodeContext): Int = 1 + SampleCodec.sizeHint(value.sample, context)
}
