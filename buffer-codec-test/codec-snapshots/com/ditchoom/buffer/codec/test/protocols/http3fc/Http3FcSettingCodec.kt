package com.ditchoom.buffer.codec.test.protocols.http3fc

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.test.protocols.quic.QuicVarintCodec
import kotlin.Int

public object Http3FcSettingCodec : Codec<Http3FcSetting> {
  override val wireSize: WireSize = QuicVarintCodec.wireSize + QuicVarintCodec.wireSize

  override fun wireSize(`value`: Http3FcSetting, context: EncodeContext): WireSize = QuicVarintCodec.wireSize(value.identifier, context) + QuicVarintCodec.wireSize(value.value, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Http3FcSetting {
    val identifier = QuicVarintCodec.decode(buffer, context)
    val value = QuicVarintCodec.decode(buffer, context)
    return Http3FcSetting(identifier = identifier, value = value)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Http3FcSetting,
    context: EncodeContext,
  ) {
    QuicVarintCodec.encode(buffer, value.identifier, context)
    QuicVarintCodec.encode(buffer, value.value, context)
  }

  override fun sizeHint(`value`: Http3FcSetting, context: EncodeContext): Int = 0
}
