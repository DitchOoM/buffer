package com.ditchoom.buffer.codec.test.protocols.usecodecscalar

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int

public object DispatchVarintUnionMarkerCodec : Codec<DispatchVarintUnion.Marker>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): DispatchVarintUnion.Marker = DispatchVarintUnion.Marker

  override fun encode(
    buffer: WriteBuffer,
    `value`: DispatchVarintUnion.Marker,
    context: EncodeContext,
  ) {
  }

  override fun wireSize(`value`: DispatchVarintUnion.Marker, context: EncodeContext): WireSize = WireSize.exact(0)

  override fun sizeHint(`value`: DispatchVarintUnion.Marker, context: EncodeContext): Int = 0

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 0L)
}
