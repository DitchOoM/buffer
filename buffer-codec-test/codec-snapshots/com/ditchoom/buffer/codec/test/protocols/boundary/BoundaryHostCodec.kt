package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DEFAULT_TEXT_POLICY
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int

public object BoundaryHostCodec : Codec<BoundaryHost> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): BoundaryHost {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val hostPrefixRaw = buffer.readShort()
    val hostPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) hostPrefixRaw else swapBytes(hostPrefixRaw)).toUShort().toUInt()
    val hostLength = hostPrefix.toInt()
    val host = buffer.readText(hostLength, __textPolicy)
    val disp = BoundaryDispCodec.decode(buffer, context)
    return BoundaryHost(host = host, disp = disp)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: BoundaryHost,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val hostSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val hostBodyStart = buffer.position()
    buffer.writeText(value.host, __textPolicy)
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

  override fun wireSize(`value`: BoundaryHost, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: BoundaryHost, context: EncodeContext): Int = 2 + value.host.length + BoundaryDispCodec.sizeHint(value.disp, context)

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult = PeekResult.NoFraming
}
