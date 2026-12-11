package com.ditchoom.buffer.codec.test.protocols.simple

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

public object CommandPingCodec : BoundedCodec<Command.Ping>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(8.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Command.Ping {
    val ts = buffer.readLong()
    return Command.Ping(ts = ts)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Command.Ping,
    context: EncodeContext,
  ) {
    buffer.writeLong(value.ts)
  }

  override fun sizeHint(`value`: Command.Ping, context: EncodeContext): Int = 8

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 8L)
}
