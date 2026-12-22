package com.ditchoom.buffer.codec.test.protocols.packed

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUShort
import kotlin.Int

public object EnvelopeTwinCodec : BoundedCodec<EnvelopeTwin> {
  override val wireSize: WireSize = WireSize.exact(3.bytes) + ReadingTwinCodec.wireSize

  override fun wireSize(`value`: EnvelopeTwin, context: EncodeContext): WireSize = WireSize.exact(3.bytes) + ReadingTwinCodec.wireSize(value.reading, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): EnvelopeTwin {
    val id = buffer.readUShort()
    val reading = ReadingTwinCodec.decode(buffer, context)
    val tail = buffer.readUByte()
    return EnvelopeTwin(id = id, reading = reading, tail = tail)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: EnvelopeTwin,
    context: EncodeContext,
  ) {
    buffer.writeUShort(value.id)
    ReadingTwinCodec.encode(buffer, value.reading, context)
    buffer.writeUByte(value.tail)
  }

  override fun sizeHint(`value`: EnvelopeTwin, context: EncodeContext): Int = 3 + ReadingTwinCodec.sizeHint(value.reading, context)
}
