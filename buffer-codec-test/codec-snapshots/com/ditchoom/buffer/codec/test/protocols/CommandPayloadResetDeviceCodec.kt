package com.ditchoom.buffer.codec.test.protocols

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

public object CommandPayloadResetDeviceCodec : BoundedCodec<CommandPayload.ResetDevice>,
    FrameDetector {
  override val wireSize: WireSize = WireSize.exact(0.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CommandPayload.ResetDevice = CommandPayload.ResetDevice

  override fun encode(
    buffer: WriteBuffer,
    `value`: CommandPayload.ResetDevice,
    context: EncodeContext,
  ) {
  }

  override fun sizeHint(`value`: CommandPayload.ResetDevice, context: EncodeContext): Int = 0

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 0L)
}
