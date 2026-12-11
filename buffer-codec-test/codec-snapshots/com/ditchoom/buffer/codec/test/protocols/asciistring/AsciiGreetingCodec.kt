package com.ditchoom.buffer.codec.test.protocols.asciistring

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.AsciiStringCodec
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.RegionPastLimitException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object AsciiGreetingCodec : Codec<AsciiGreeting>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): AsciiGreeting {
    val commandPrefixRaw = buffer.readShort()
    val commandPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) commandPrefixRaw else swapBytes(commandPrefixRaw)).toUShort().toUInt()
    val commandLength = commandPrefix.toInt()
    if (commandLength > buffer.remaining()) {
      throw RegionPastLimitException("AsciiGreeting.command", buffer.position(), commandLength, buffer.remaining())
    }
    val __commandOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + commandLength)
    val command = try {
      AsciiStringCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(__commandOuterLimit)
    }
    return AsciiGreeting(command = command)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: AsciiGreeting,
    context: EncodeContext,
  ) {
    val commandSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val commandBodyStart = buffer.position()
    AsciiStringCodec.encode(buffer, value.command, context)
    val commandEndPosition = buffer.position()
    val commandByteCount = commandEndPosition - commandBodyStart
    if (commandByteCount > 65_535) {
      throw EncodeException(fieldPath = "AsciiGreeting.command", reason = """encoded payload byte length ${commandByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(commandSizePosition)
    val commandPrefix = commandByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) commandPrefix.toShort() else swapBytes(commandPrefix.toShort()))
    buffer.position(commandEndPosition)
  }

  override fun wireSize(`value`: AsciiGreeting, context: EncodeContext): WireSize {
    val __commandSize = 2 + AsciiStringCodec.wireSize(value.command, context).fold(exact = { it }) { return WireSize.Unknown }
    return WireSize.exact(0 + __commandSize)
  }

  override fun sizeHint(`value`: AsciiGreeting, context: EncodeContext): Int = 2

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val commandPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val commandPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val commandPrefix = ((commandPrefixB0 shl 8) or commandPrefixB1).toUInt()
    if (commandPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + commandPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + commandPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
