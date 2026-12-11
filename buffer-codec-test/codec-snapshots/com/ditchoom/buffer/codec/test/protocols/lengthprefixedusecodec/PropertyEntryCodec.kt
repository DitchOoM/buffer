package com.ditchoom.buffer.codec.test.protocols.lengthprefixedusecodec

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
import com.ditchoom.buffer.readUInt
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUInt
import kotlin.Int

public object PropertyEntryCodec : BoundedCodec<PropertyEntry>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(5.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): PropertyEntry {
    val id = buffer.readUByte()
    val value = buffer.readUInt()
    return PropertyEntry(id = id, value = value)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: PropertyEntry,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.id)
    buffer.writeUInt(value.value)
  }

  override fun sizeHint(`value`: PropertyEntry, context: EncodeContext): Int = 5

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 5L)
}
