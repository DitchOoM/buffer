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

public object LittleReadingTwinCodec : BoundedCodec<LittleReadingTwin>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(8.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): LittleReadingTwin {
    val __batch1Raw = buffer.readLong()
    val __batch1 = if (buffer.byteOrder == ByteOrder.LITTLE_ENDIAN) __batch1Raw else swapBytes(__batch1Raw)
    val celsius = Float.fromBits((__batch1 and 0xFFFFFFFFL).toInt())
    val seconds = (__batch1 ushr 32 and 0xFFFFL).toShort()
    val sensor = (__batch1 ushr 48 and 0xFFFFL).toShort()
    return LittleReadingTwin(celsius = celsius, seconds = seconds, sensor = sensor)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: LittleReadingTwin,
    context: EncodeContext,
  ) {
    val __batch2 = (value.celsius.toRawBits().toLong() and 0xFFFFFFFFL) or ((value.seconds.toLong() and 0xFFFFL) shl 32) or ((value.sensor.toLong() and 0xFFFFL) shl 48)
    buffer.writeLong(if (buffer.byteOrder == ByteOrder.LITTLE_ENDIAN) __batch2 else swapBytes(__batch2))
  }

  override fun sizeHint(`value`: LittleReadingTwin, context: EncodeContext): Int = 8

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 8L)
}
