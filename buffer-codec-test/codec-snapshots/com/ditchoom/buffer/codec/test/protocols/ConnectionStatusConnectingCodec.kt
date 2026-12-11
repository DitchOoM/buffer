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
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object ConnectionStatusConnectingCodec : BoundedCodec<ConnectionStatus.Connecting>,
    FrameDetector {
  override val wireSize: WireSize = WireSize.exact(1.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): ConnectionStatus.Connecting {
    val attempt = buffer.readUByte()
    return ConnectionStatus.Connecting(attempt = attempt)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: ConnectionStatus.Connecting,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.attempt)
  }

  override fun sizeHint(`value`: ConnectionStatus.Connecting, context: EncodeContext): Int = 1

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 1L)
}
