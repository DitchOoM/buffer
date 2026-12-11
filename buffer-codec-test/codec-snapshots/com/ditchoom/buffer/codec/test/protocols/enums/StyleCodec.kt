package com.ditchoom.buffer.codec.test.protocols.enums

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.UnsignedVarIntCodec
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object StyleCodec : BoundedCodec<Style> {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + UnsignedVarIntCodec.wireSize + UnsignedVarIntCodec.wireSize

  override fun wireSize(`value`: Style, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + WireSize.exact(UnsignedVarIntCodec.encodedLength(value.color.ordinal.toUInt()).bytes) + WireSize.exact(UnsignedVarIntCodec.encodedLength(value.priority.ordinal.toUInt()).bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Style {
    val __colorOrdinal = UnsignedVarIntCodec.decode(buffer, context).toInt()
    val color = Color.entries.getOrElse(__colorOrdinal) { Color.Unknown }
    val __priorityOrdinal = UnsignedVarIntCodec.decode(buffer, context).toInt()
    val priority = Priority.entries.getOrElse(__priorityOrdinal) { throw DecodeException(fieldPath = "Style.priority", bufferPosition = buffer.position(), expected = "an ordinal in 0 until 3", actual = __priorityOrdinal.toString()) }
    val weight = buffer.readUByte()
    return Style(color = color, priority = priority, weight = weight)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Style,
    context: EncodeContext,
  ) {
    UnsignedVarIntCodec.encode(buffer, value.color.ordinal.toUInt(), context)
    UnsignedVarIntCodec.encode(buffer, value.priority.ordinal.toUInt(), context)
    buffer.writeUByte(value.weight)
  }

  override fun sizeHint(`value`: Style, context: EncodeContext): Int = 3
}
