package com.ditchoom.buffer.codec.test.protocols.mqtt.suback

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

public object MqttV3SubAckReturnCodeRawCodec : Codec<MqttV3SubAckReturnCodeRaw>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV3SubAckReturnCodeRaw {
    val raw = buffer.readUByte()
    return MqttV3SubAckReturnCodeRaw(raw = raw)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttV3SubAckReturnCodeRaw,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.raw)
  }

  override fun wireSize(`value`: MqttV3SubAckReturnCodeRaw, context: EncodeContext): WireSize = WireSize.exact(1)

  override fun sizeHint(`value`: MqttV3SubAckReturnCodeRaw, context: EncodeContext): Int = 1

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 1L)
}
