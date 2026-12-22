package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.writeUShort
import kotlin.Int
import kotlin.UByte

public object TaggedCodec : Encoder<Tagged> {
  public val wireSize: WireSize = WireSize.exact(2.bytes) + SampleCodec.wireSize

  override fun wireSize(`value`: Tagged, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + SampleCodec.wireSize(value.sample, context)

  public fun decode(
    buffer: ReadBuffer,
    context: DecodeContext,
    region: UByte,
    sensor: SensorId,
  ): Tagged {
    val id = buffer.readUShort()
    val sample = SampleCodec.decode(buffer, context, sensor)
    return Tagged(id = id, sample = sample, region = region)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Tagged,
    context: EncodeContext,
  ) {
    buffer.writeUShort(value.id)
    SampleCodec.encode(buffer, value.sample, context)
  }

  override fun sizeHint(`value`: Tagged, context: EncodeContext): Int = 2 + SampleCodec.sizeHint(value.sample, context)
}
