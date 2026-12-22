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
import kotlin.Int

public object ReadingTwinCodec : BoundedCodec<ReadingTwin>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(8.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): ReadingTwin {
    val __batch1 = buffer.readLong()
    val celsius: kotlin.Float
    val seconds: kotlin.Short
    val sensor: kotlin.Short
    if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) {
      celsius = Float.fromBits((__batch1 ushr 32 and 0xFFFFFFFFL).toInt())
      seconds = (__batch1 ushr 16 and 0xFFFFL).toShort()
      sensor = (__batch1 and 0xFFFFL).toShort()
    } else {
      celsius = Float.fromBits((__batch1 and 0xFFFFFFFFL).toInt())
      seconds = (__batch1 ushr 32 and 0xFFFFL).toShort()
      sensor = (__batch1 ushr 48 and 0xFFFFL).toShort()
    }
    return ReadingTwin(celsius = celsius, seconds = seconds, sensor = sensor)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: ReadingTwin,
    context: EncodeContext,
  ) {
    if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) {
      buffer.writeLong(((value.celsius.toRawBits().toLong() and 0xFFFFFFFFL) shl 32) or ((value.seconds.toLong() and 0xFFFFL) shl 16) or (value.sensor.toLong() and 0xFFFFL))
    } else {
      buffer.writeLong((value.celsius.toRawBits().toLong() and 0xFFFFFFFFL) or ((value.seconds.toLong() and 0xFFFFL) shl 32) or ((value.sensor.toLong() and 0xFFFFL) shl 48))
    }
  }

  override fun sizeHint(`value`: ReadingTwin, context: EncodeContext): Int = 8

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 8L)
}
