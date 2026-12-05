package com.ditchoom.buffer.codec.test.protocols.mqttv5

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

public object MqttV5PropertyAssignedClientIdentifierCodec : Codec<MqttV5Property.AssignedClientIdentifier> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Property.AssignedClientIdentifier {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val id = MqttV5PropertyId(buffer.readUByte())
    val valuePrefixRaw = buffer.readShort()
    val valuePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) valuePrefixRaw else swapBytes(valuePrefixRaw)).toUShort().toUInt()
    val valueLength = valuePrefix.toInt()
    val value = buffer.readText(valueLength, __textPolicy)
    return MqttV5Property.AssignedClientIdentifier(id = id, value = value)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttV5Property.AssignedClientIdentifier,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    buffer.writeUByte(value.id.raw)
    val valueSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val valueBodyStart = buffer.position()
    buffer.writeText(value.value, __textPolicy)
    val valueEndPosition = buffer.position()
    val valueByteCount = valueEndPosition - valueBodyStart
    if (valueByteCount > 65_535) {
      throw EncodeException(fieldPath = "AssignedClientIdentifier.value", reason = """UTF-8 byte length ${valueByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(valueSizePosition)
    val valuePrefix = valueByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) valuePrefix.toShort() else swapBytes(valuePrefix.toShort()))
    buffer.position(valueEndPosition)
  }

  override fun wireSize(`value`: MqttV5Property.AssignedClientIdentifier, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: MqttV5Property.AssignedClientIdentifier, context: EncodeContext): Int = 3 + value.value.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return PeekResult.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val valuePrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val valuePrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val valuePrefix = ((valuePrefixB0 shl 8) or valuePrefixB1).toUInt()
    if (valuePrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + valuePrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + valuePrefix.toInt()
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
