package com.ditchoom.buffer.codec.test.protocols.multibytedisc

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int

public object SignedSelectorFrameNineCodec : Codec<SignedSelectorFrame.Nine>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): SignedSelectorFrame.Nine {
    val selectorRaw = buffer.readLong()
    val selector = SignedSelector(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) selectorRaw else swapBytes(selectorRaw))
    val payload = buffer.readInt()
    return SignedSelectorFrame.Nine(selector = selector, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SignedSelectorFrame.Nine,
    context: EncodeContext,
  ) {
    val selectorRaw = value.selector.raw
    buffer.writeLong(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) selectorRaw else swapBytes(selectorRaw))
    buffer.writeInt(value.payload)
  }

  override fun wireSize(`value`: SignedSelectorFrame.Nine, context: EncodeContext): WireSize = WireSize.exact(12)

  override fun sizeHint(`value`: SignedSelectorFrame.Nine, context: EncodeContext): Int = 12

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 12L)
}
