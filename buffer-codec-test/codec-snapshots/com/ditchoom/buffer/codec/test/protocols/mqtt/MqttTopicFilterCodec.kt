package com.ditchoom.buffer.codec.test.protocols.mqtt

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

public object MqttTopicFilterCodec : Codec<MqttTopicFilter> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttTopicFilter {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val filterPrefixRaw = buffer.readShort()
    val filterPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) filterPrefixRaw else swapBytes(filterPrefixRaw)).toUShort().toUInt()
    val filterLength = filterPrefix.toInt()
    val filter = buffer.readText(filterLength, __textPolicy)
    val qos = buffer.readUByte()
    return MqttTopicFilter(filter = filter, qos = qos)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttTopicFilter,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val filterSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val filterBodyStart = buffer.position()
    buffer.writeText(value.filter, __textPolicy)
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

  override fun wireSize(`value`: MqttTopicFilter, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: MqttTopicFilter, context: EncodeContext): Int = 3 + value.filter.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val filterPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val filterPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val filterPrefix = ((filterPrefixB0 shl 8) or filterPrefixB1).toUInt()
    if (filterPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + filterPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + filterPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 1) return PeekResult.NeedsMoreData
    __offset += 1
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
