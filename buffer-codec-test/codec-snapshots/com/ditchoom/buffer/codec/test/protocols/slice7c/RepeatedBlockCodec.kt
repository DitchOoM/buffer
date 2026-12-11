package com.ditchoom.buffer.codec.test.protocols.slice7c

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object RepeatedBlockCodec : Codec<RepeatedBlock>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): RepeatedBlock {
    val blockIdRaw = buffer.readShort()
    val blockId = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) blockIdRaw else swapBytes(blockIdRaw)).toUShort()
    val blockKind = buffer.readUByte()
    return RepeatedBlock(blockId = blockId, blockKind = blockKind)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: RepeatedBlock,
    context: EncodeContext,
  ) {
    val blockIdRaw = value.blockId.toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) blockIdRaw else swapBytes(blockIdRaw))
    buffer.writeUByte(value.blockKind)
  }

  override fun wireSize(`value`: RepeatedBlock, context: EncodeContext): WireSize = WireSize.exact(3)

  override fun sizeHint(`value`: RepeatedBlock, context: EncodeContext): Int = 3

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 3L)
}
