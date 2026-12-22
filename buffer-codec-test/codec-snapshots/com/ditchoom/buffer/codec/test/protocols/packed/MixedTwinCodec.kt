package com.ditchoom.buffer.codec.test.protocols.packed

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUInt
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUInt
import com.ditchoom.buffer.writeUShort
import kotlin.Int

public object MixedTwinCodec : BoundedCodec<MixedTwin>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(8.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MixedTwin {
    val on = buffer.readByte() != 0.toByte()
    val small = buffer.readByte()
    val ushort = buffer.readUShort()
    val count = buffer.readUInt()
    return MixedTwin(on = on, small = small, ushort = ushort, count = count)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MixedTwin,
    context: EncodeContext,
  ) {
    buffer.writeByte(if (value.on) 1.toByte() else 0.toByte())
    buffer.writeByte(value.small)
    buffer.writeUShort(value.ushort)
    buffer.writeUInt(value.count)
  }

  override fun sizeHint(`value`: MixedTwin, context: EncodeContext): Int = 8

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 8L)
}
