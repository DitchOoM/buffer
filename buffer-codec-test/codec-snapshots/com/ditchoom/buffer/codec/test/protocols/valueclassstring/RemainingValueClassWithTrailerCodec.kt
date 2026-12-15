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
import com.ditchoom.buffer.readUInt
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUInt
import kotlin.Int

public object RemainingValueClassWithTrailerCodec : Codec<RemainingValueClassWithTrailer> {
  override val wireSize: WireSize = WireSize.exact(5.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: RemainingValueClassWithTrailer, context: EncodeContext): WireSize = WireSize.exact(5.bytes) + WireSize.text(value.id.value.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): RemainingValueClassWithTrailer {
    val kind = buffer.readByte()
    val id = SessionId(buffer.readText(buffer.remaining() - 4, context.textPolicy()))
    val crc = buffer.readUInt()
    return RemainingValueClassWithTrailer(kind = kind, id = id, crc = crc)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: RemainingValueClassWithTrailer,
    context: EncodeContext,
  ) {
    buffer.writeByte(value.kind)
    buffer.writeText(value.id.value, context.textPolicy())
    buffer.writeUInt(value.crc)
  }

  override fun sizeHint(`value`: RemainingValueClassWithTrailer, context: EncodeContext): Int = 5 + value.id.value.length
}
