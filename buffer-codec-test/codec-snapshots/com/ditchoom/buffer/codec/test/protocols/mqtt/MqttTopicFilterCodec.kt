package com.ditchoom.buffer.codec.test.protocols.mqtt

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
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object MqttTopicFilterCodec : BoundedCodec<MqttTopicFilter>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(3.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: MqttTopicFilter, context: EncodeContext): WireSize = WireSize.exact(3.bytes) + WireSize.text(value.filter.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttTopicFilter {
    val filterPrefixRaw = buffer.readShort()
    val filterPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) filterPrefixRaw else swapBytes(filterPrefixRaw)).toUShort().toUInt()
    val filterLength = filterPrefix.toInt()
    val filter = buffer.readText(filterLength, context.textPolicy())
    val qos = buffer.readUByte()
    return MqttTopicFilter(filter = filter, qos = qos)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttTopicFilter,
    context: EncodeContext,
  ) {
    val filterSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val filterBodyStart = buffer.position()
    buffer.writeText(value.filter, context.textPolicy())
    val filterEndPosition = buffer.position()
    val filterByteCount = filterEndPosition - filterBodyStart
    if (filterByteCount > 65_535) {
      throw EncodeException(fieldPath = "MqttTopicFilter.filter", reason = """UTF-8 byte length ${filterByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(filterSizePosition)
    val filterPrefix = filterByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) filterPrefix.toShort() else swapBytes(filterPrefix.toShort()))
    buffer.position(filterEndPosition)
    buffer.writeUByte(value.qos)
  }

  override fun sizeHint(`value`: MqttTopicFilter, context: EncodeContext): Int = 3 + value.filter.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val filterPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val filterPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val filterPrefix = ((filterPrefixB0 shl 8) or filterPrefixB1).toUInt()
    if (filterPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + filterPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + filterPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    return FrameSize.declared(0, __offset.toLong())
  }
}
