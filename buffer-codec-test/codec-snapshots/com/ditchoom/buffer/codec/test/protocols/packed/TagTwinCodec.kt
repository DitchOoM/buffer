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
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUShort
import kotlin.Int

public object TagTwinCodec : BoundedCodec<TagTwin>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(3.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): TagTwin {
    val kind = buffer.readUByte()
    val id = buffer.readUShort()
    return TagTwin(kind = kind, id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: TagTwin,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.kind)
    buffer.writeUShort(value.id)
  }

  override fun sizeHint(`value`: TagTwin, context: EncodeContext): Int = 3

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 3L)
}
