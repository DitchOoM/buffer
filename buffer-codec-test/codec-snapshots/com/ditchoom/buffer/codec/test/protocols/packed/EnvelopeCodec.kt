package com.ditchoom.buffer.codec.test.protocols.packed

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUShort
import kotlin.Int

public object EnvelopeCodec : Codec<Envelope> {
  override val wireSize: WireSize = WireSize.exact(3.bytes) + ReadingCodec.wireSize

  override fun wireSize(`value`: Envelope, context: EncodeContext): WireSize = WireSize.exact(3.bytes) + ReadingCodec.wireSize(value.reading, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Envelope {
    val id = buffer.readUShort()
    val reading = ReadingCodec.decode(buffer, context)
    val tail = buffer.readUByte()
    return Envelope(id = id, reading = reading, tail = tail)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Envelope,
    context: EncodeContext,
  ) {
    buffer.writeUShort(value.id)
    ReadingCodec.encode(buffer, value.reading, context)
    buffer.writeUByte(value.tail)
  }

  override fun sizeHint(`value`: Envelope, context: EncodeContext): Int = 3
}
