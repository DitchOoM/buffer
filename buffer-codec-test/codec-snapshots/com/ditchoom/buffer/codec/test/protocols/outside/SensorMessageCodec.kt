package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.WireSize
import kotlin.Int

public object SensorMessageCodec : Encoder<SensorMessage> {
  public val wireSize: WireSize = SensorReadingCodec.wireSize

  override fun wireSize(`value`: SensorMessage, context: EncodeContext): WireSize = SensorReadingCodec.wireSize(value.reading, context)

  public fun decode(
    buffer: ReadBuffer,
    context: DecodeContext,
    sensor: SensorId,
  ): SensorMessage {
    val reading = SensorReadingCodec.decode(buffer, context)
    return SensorMessage(reading = reading, sensor = sensor)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SensorMessage,
    context: EncodeContext,
  ) {
    SensorReadingCodec.encode(buffer, value.reading, context)
  }

  override fun sizeHint(`value`: SensorMessage, context: EncodeContext): Int = 0
}
