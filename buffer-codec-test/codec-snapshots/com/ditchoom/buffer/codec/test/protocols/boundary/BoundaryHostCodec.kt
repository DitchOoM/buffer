package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object BoundaryHostCodec : BoundedCodec<BoundaryHost> {
  override val wireSize: WireSize =
      WireSize.exact(2.bytes) + WireSize.atMost(65_535.bytes) + BoundaryDispCodec.wireSize

  override fun wireSize(`value`: BoundaryHost, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.text(value.host.length, Utf8.Strict) + BoundaryDispCodec.wireSize(value.disp, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): BoundaryHost {
    val hostPrefixRaw = buffer.readShort()
    val hostPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) hostPrefixRaw else swapBytes(hostPrefixRaw)).toUShort().toUInt()
    val hostLength = hostPrefix.toInt()
    val host = buffer.readText(hostLength, context.textPolicy())
    val disp = BoundaryDispCodec.decode(buffer, context)
    return BoundaryHost(host = host, disp = disp)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: BoundaryHost,
    context: EncodeContext,
  ) {
    val hostSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val hostBodyStart = buffer.position()
    buffer.writeText(value.host, context.textPolicy())
    val hostEndPosition = buffer.position()
    val hostByteCount = hostEndPosition - hostBodyStart
    if (hostByteCount > 65_535) {
      throw EncodeException(fieldPath = "BoundaryHost.host", reason = """UTF-8 byte length ${hostByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(hostSizePosition)
    val hostPrefix = hostByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) hostPrefix.toShort() else swapBytes(hostPrefix.toShort()))
    buffer.position(hostEndPosition)
    BoundaryDispCodec.encode(buffer, value.disp, context)
  }

  override fun sizeHint(`value`: BoundaryHost, context: EncodeContext): Int = 2 + value.host.length + BoundaryDispCodec.sizeHint(value.disp, context)
}
