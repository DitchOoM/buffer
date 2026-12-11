package com.ditchoom.buffer.codec.test.protocols.http2

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.RegionPastLimitException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.readUInt
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUInt
import kotlin.Int

public object Http2SettingsFrameCodec : Codec<Http2SettingsFrame>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(9.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: Http2SettingsFrame, context: EncodeContext): WireSize = WireSize.exact(9.bytes) + WireSize.exact(value.length.toInt().bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Http2SettingsFrame {
    val lengthB0 = buffer.readUByte().toUInt()
    val lengthB1 = buffer.readUByte().toUInt()
    val lengthB2 = buffer.readUByte().toUInt()
    val length = ((lengthB0 shl 16) or (lengthB1 shl 8) or lengthB2)
    val __batch1Raw = buffer.readShort().toInt() and 0xFFFF
    val __batch1 = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch1Raw else swapBytes(__batch1Raw.toShort()).toInt() and 0xFFFF
    val type = (__batch1 ushr 8 and 0xFF).toUByte()
    val flags = (__batch1 and 0xFF).toUByte()
    val streamId = Http2StreamId(buffer.readUInt())
    if (length > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = length.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val entriesBytes = length.toInt()
    if (entriesBytes > buffer.remaining()) {
      throw RegionPastLimitException("Http2SettingsFrame.entries", buffer.position(), (entriesBytes).bytes, (buffer.remaining()).bytes)
    }
    val entriesOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + entriesBytes)
    val entries = mutableListOf<Http2Setting>()
    try {
      while (buffer.position() < buffer.limit()) {
        entries += Http2SettingCodec.decode(buffer, context)
      }
    } finally {
      buffer.setLimit(entriesOuterLimit)
    }
    return Http2SettingsFrame(length = length, type = type, flags = flags, streamId = streamId, entries = entries)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Http2SettingsFrame,
    context: EncodeContext,
  ) {
    if (value.length > ((1u shl 24) - 1u)) {
      throw EncodeException(fieldPath = "Http2SettingsFrame.length", reason = "value exceeds @WireBytes(3) range (max 16777215)")
    }
    buffer.writeUByte(((value.length shr 16) and 0xFFu).toUByte())
    buffer.writeUByte(((value.length shr 8) and 0xFFu).toUByte())
    buffer.writeUByte((value.length and 0xFFu).toUByte())
    val __batch2 = (((value.type.toInt() and 0xFF) shl 8) or (value.flags.toInt() and 0xFF)).toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __batch2 else swapBytes(__batch2))
    buffer.writeUInt(value.streamId.raw)
    for (__elem in value.entries) {
      Http2SettingCodec.encode(buffer, __elem, context)
    }
  }

  override fun sizeHint(`value`: Http2SettingsFrame, context: EncodeContext): Int = 9

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 3) return FrameSize.NeedsMoreData
    val lengthB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val lengthB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val lengthB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val length = ((lengthB0 shl 16) or (lengthB1 shl 8) or lengthB2).toUInt()
    __offset += 3
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    __offset += 4
    if (length > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = length.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val entriesBytes = length.toInt()
    if (entriesBytes < 0 || entriesBytes > Int.MAX_VALUE - __offset) {
      throw FrameTooLargeException(declaredBytes = if (entriesBytes < 0) entriesBytes.toLong() else __offset.toLong() + entriesBytes, maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += entriesBytes
    return FrameSize.declared(0, __offset.toLong())
  }
}
