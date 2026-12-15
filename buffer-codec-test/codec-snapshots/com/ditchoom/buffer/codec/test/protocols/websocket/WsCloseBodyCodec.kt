package com.ditchoom.buffer.codec.test.protocols.websocket

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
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
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import kotlin.Int

public object WsCloseBodyCodec : Codec<WsCloseBody> {
  override val wireSize: WireSize = WireSize.exact(2.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: WsCloseBody, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.text(value.reason.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WsCloseBody {
    val statusCodeRaw = buffer.readShort()
    val statusCode = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) statusCodeRaw else swapBytes(statusCodeRaw)).toUShort()
    val reason = buffer.readText(buffer.remaining(), context.textPolicy())
    return WsCloseBody(statusCode = statusCode, reason = reason)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WsCloseBody,
    context: EncodeContext,
  ) {
    val statusCodeRaw = value.statusCode.toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) statusCodeRaw else swapBytes(statusCodeRaw))
    buffer.writeText(value.reason, context.textPolicy())
  }

  override fun sizeHint(`value`: WsCloseBody, context: EncodeContext): Int = 2 + value.reason.length
}
