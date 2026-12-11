package com.ditchoom.buffer.codec.test.protocols.mqtt.suback

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object MqttV3SubAckReturnCodeSuccessMaximumQoS2Codec : BoundedCodec<MqttV3SubAckReturnCode.SuccessMaximumQoS2>,
    FrameDetector {
  override val wireSize: WireSize = WireSize.exact(1.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV3SubAckReturnCode.SuccessMaximumQoS2 {
    buffer.readUByte()
    return MqttV3SubAckReturnCode.SuccessMaximumQoS2
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttV3SubAckReturnCode.SuccessMaximumQoS2,
    context: EncodeContext,
  ) {
    buffer.writeUByte(0x2.toUByte())
  }

  override fun sizeHint(`value`: MqttV3SubAckReturnCode.SuccessMaximumQoS2, context: EncodeContext): Int = 1

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 1L)
}
