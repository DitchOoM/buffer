package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.WireSize
import kotlin.Int

public object AlertCodec : Encoder<Alert> {
  public val wireSize: WireSize = TextBodyCodec.wireSize

  override fun wireSize(`value`: Alert, context: EncodeContext): WireSize = TextBodyCodec.wireSize(value.body, context)

  public fun decode(
    buffer: ReadBuffer,
    context: DecodeContext,
    id: SensorId,
  ): Alert {
    val body = TextBodyCodec.decode(buffer, context)
    return Alert(body = body, id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Alert,
    context: EncodeContext,
  ) {
    TextBodyCodec.encode(buffer, value.body, context)
  }

  override fun sizeHint(`value`: Alert, context: EncodeContext): Int = 0
}
