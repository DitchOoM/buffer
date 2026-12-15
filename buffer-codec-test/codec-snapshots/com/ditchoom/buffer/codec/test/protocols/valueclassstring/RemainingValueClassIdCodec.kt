package com.ditchoom.buffer.codec.test.protocols.valueclassstring

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeText
import kotlin.Int

public object RemainingValueClassIdCodec : Codec<RemainingValueClassId> {
  override val wireSize: WireSize = WireSize.exact(1.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: RemainingValueClassId, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + WireSize.text(value.id.value.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): RemainingValueClassId {
    val kind = buffer.readByte()
    val id = SessionId(buffer.readText(buffer.remaining(), context.textPolicy()))
    return RemainingValueClassId(kind = kind, id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: RemainingValueClassId,
    context: EncodeContext,
  ) {
    buffer.writeByte(value.kind)
    buffer.writeText(value.id.value, context.textPolicy())
  }

  override fun sizeHint(`value`: RemainingValueClassId, context: EncodeContext): Int = 1 + value.id.value.length
}
