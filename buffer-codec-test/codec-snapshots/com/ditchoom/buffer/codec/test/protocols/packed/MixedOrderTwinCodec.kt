package com.ditchoom.buffer.codec.test.protocols.packed

import com.ditchoom.buffer.ByteOrder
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
import com.ditchoom.buffer.swapBytes
import kotlin.Int

public object MixedOrderTwinCodec : BoundedCodec<MixedOrderTwin>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(7.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MixedOrderTwin {
    val idRaw = buffer.readInt()
    val id = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idRaw else swapBytes(idRaw)
    val secondsRaw = buffer.readShort()
    val seconds = if (buffer.byteOrder == ByteOrder.LITTLE_ENDIAN) secondsRaw else swapBytes(secondsRaw)
    val flag = buffer.readByte() != 0.toByte()
    return MixedOrderTwin(id = id, seconds = seconds, flag = flag)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MixedOrderTwin,
    context: EncodeContext,
  ) {
    val idRaw = value.id
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idRaw else swapBytes(idRaw))
    val secondsRaw = value.seconds
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.LITTLE_ENDIAN) secondsRaw else swapBytes(secondsRaw))
    buffer.writeByte(if (value.flag) 1.toByte() else 0.toByte())
  }

  override fun sizeHint(`value`: MixedOrderTwin, context: EncodeContext): Int = 7

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 7L)
}
