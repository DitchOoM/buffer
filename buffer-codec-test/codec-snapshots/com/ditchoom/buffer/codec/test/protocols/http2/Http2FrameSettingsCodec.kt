package com.ditchoom.buffer.codec.test.protocols.http2

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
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

public object Http2FrameSettingsCodec : Codec<Http2Frame.Settings>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(9.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: Http2Frame.Settings, context: EncodeContext): WireSize = WireSize.exact(9.bytes) + WireSize.exact(value.header.length.bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Http2Frame.Settings {
    val headerRaw = buffer.readInt()
    val header = Http2LengthAndType((if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) headerRaw else swapBytes(headerRaw)).toUInt())
    val flags = buffer.readUByte()
    val streamId = Http2StreamId(buffer.readUInt())
    val entriesBytes = header.length
    if (entriesBytes > buffer.remaining()) {
      throw RegionPastLimitException("Settings.entries", buffer.position(), (entriesBytes).bytes, (buffer.remaining()).bytes)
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
    return Http2Frame.Settings(header = header, flags = flags, streamId = streamId, entries = entries)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Http2Frame.Settings,
    context: EncodeContext,
  ) {
    val headerRaw = value.header.raw.toInt()
    buffer.writeInt(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) headerRaw else swapBytes(headerRaw))
    buffer.writeUByte(value.flags)
    buffer.writeUInt(value.streamId.raw)
    for (__elem in value.entries) {
      Http2SettingCodec.encode(buffer, __elem, context)
    }
  }

  override fun sizeHint(`value`: Http2Frame.Settings, context: EncodeContext): Int = 9

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    val headerRawB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val headerRawB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val headerRawB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val headerRawB3 = stream.peekByte(baseOffset + __offset + 3).toInt() and 0xFF
    val headerRaw = ((headerRawB0 shl 24) or (headerRawB1 shl 16) or (headerRawB2 shl 8) or headerRawB3).toUInt()
    val header = Http2LengthAndType(headerRaw)
    __offset += 4
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 4) return FrameSize.NeedsMoreData
    __offset += 4
    val entriesBytes = header.length
    if (entriesBytes < 0 || entriesBytes > Int.MAX_VALUE - __offset) {
      throw FrameTooLargeException(declaredBytes = if (entriesBytes < 0) entriesBytes.toLong() else __offset.toLong() + entriesBytes, maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += entriesBytes
    return FrameSize.declared(0, __offset.toLong())
  }
}
