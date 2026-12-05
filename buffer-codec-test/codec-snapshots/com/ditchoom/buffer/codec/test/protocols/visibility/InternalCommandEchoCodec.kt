package com.ditchoom.buffer.codec.test.protocols.visibility

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DEFAULT_TEXT_POLICY
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int

internal object InternalCommandEchoCodec : Codec<InternalCommand.Echo> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): InternalCommand.Echo {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val msgPrefixRaw = buffer.readShort()
    val msgPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) msgPrefixRaw else swapBytes(msgPrefixRaw)).toUShort().toUInt()
    val msgLength = msgPrefix.toInt()
    val msg = buffer.readText(msgLength, __textPolicy)
    return InternalCommand.Echo(msg = msg)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: InternalCommand.Echo,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val msgSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val msgBodyStart = buffer.position()
    buffer.writeText(value.msg, __textPolicy)
    val msgEndPosition = buffer.position()
    val msgByteCount = msgEndPosition - msgBodyStart
    if (msgByteCount > 65_535) {
      throw EncodeException(fieldPath = "Echo.msg", reason = """UTF-8 byte length ${msgByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(msgSizePosition)
    val msgPrefix = msgByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) msgPrefix.toShort() else swapBytes(msgPrefix.toShort()))
    buffer.position(msgEndPosition)
  }

  override fun wireSize(`value`: InternalCommand.Echo, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: InternalCommand.Echo, context: EncodeContext): Int = 2 + value.msg.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val msgPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val msgPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val msgPrefix = ((msgPrefixB0 shl 8) or msgPrefixB1).toUInt()
    if (msgPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + msgPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + msgPrefix.toInt()
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
