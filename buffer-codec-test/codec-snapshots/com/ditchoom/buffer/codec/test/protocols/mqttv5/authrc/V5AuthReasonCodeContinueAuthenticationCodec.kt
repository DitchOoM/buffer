package com.ditchoom.buffer.codec.test.protocols.mqttv5.authrc

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object V5AuthReasonCodeContinueAuthenticationCodec : Codec<V5AuthReasonCode.ContinueAuthentication>,
    FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): V5AuthReasonCode.ContinueAuthentication {
    val id = V5AuthReasonCodeRaw(buffer.readUByte())
    return V5AuthReasonCode.ContinueAuthentication(id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: V5AuthReasonCode.ContinueAuthentication,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.id.raw)
  }

  override fun wireSize(`value`: V5AuthReasonCode.ContinueAuthentication, context: EncodeContext): WireSize = WireSize.exact(1)

  override fun sizeHint(`value`: V5AuthReasonCode.ContinueAuthentication, context: EncodeContext): Int = 1

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 1L)
}
