package com.ditchoom.buffer.codec.test.protocols.visibility

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

internal object InternalCommandEchoCodec : BoundedCodec<InternalCommand.Echo>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(2.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: InternalCommand.Echo, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.text(value.msg.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): InternalCommand.Echo {
    val msgPrefixRaw = buffer.readShort()
    val msgPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) msgPrefixRaw else swapBytes(msgPrefixRaw)).toUShort().toUInt()
    val msgLength = msgPrefix.toInt()
    val msg = buffer.readText(msgLength, context.textPolicy())
    return InternalCommand.Echo(msg = msg)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: InternalCommand.Echo,
    context: EncodeContext,
  ) {
    val msgSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val msgBodyStart = buffer.position()
    buffer.writeText(value.msg, context.textPolicy())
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

  override fun sizeHint(`value`: InternalCommand.Echo, context: EncodeContext): Int = 2 + value.msg.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val msgPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val msgPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val msgPrefix = ((msgPrefixB0 shl 8) or msgPrefixB1).toUInt()
    if (msgPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + msgPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + msgPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
