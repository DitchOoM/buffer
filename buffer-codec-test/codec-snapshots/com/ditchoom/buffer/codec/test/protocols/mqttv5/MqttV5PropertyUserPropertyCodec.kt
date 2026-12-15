package com.ditchoom.buffer.codec.test.protocols.mqttv5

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

public object MqttV5PropertyUserPropertyCodec : BoundedCodec<MqttV5Property.UserProperty>,
    FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(5.bytes) + WireSize.atMost(65_535.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: MqttV5Property.UserProperty, context: EncodeContext): WireSize = WireSize.exact(5.bytes) + WireSize.text(value.key.length, Utf8.Strict) + WireSize.text(value.value.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Property.UserProperty {
    val id = MqttV5PropertyId(buffer.readUByte())
    val keyPrefixRaw = buffer.readShort()
    val keyPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) keyPrefixRaw else swapBytes(keyPrefixRaw)).toUShort().toUInt()
    val keyLength = keyPrefix.toInt()
    val key = buffer.readText(keyLength, context.textPolicy())
    val valuePrefixRaw = buffer.readShort()
    val valuePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) valuePrefixRaw else swapBytes(valuePrefixRaw)).toUShort().toUInt()
    val valueLength = valuePrefix.toInt()
    val value = buffer.readText(valueLength, context.textPolicy())
    return MqttV5Property.UserProperty(id = id, key = key, value = value)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttV5Property.UserProperty,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.id.raw)
    val keySizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val keyBodyStart = buffer.position()
    buffer.writeText(value.key, context.textPolicy())
    val keyEndPosition = buffer.position()
    val keyByteCount = keyEndPosition - keyBodyStart
    if (keyByteCount > 65_535) {
      throw EncodeException(fieldPath = "UserProperty.key", reason = """UTF-8 byte length ${keyByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(keySizePosition)
    val keyPrefix = keyByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) keyPrefix.toShort() else swapBytes(keyPrefix.toShort()))
    buffer.position(keyEndPosition)
    val valueSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val valueBodyStart = buffer.position()
    buffer.writeText(value.value, context.textPolicy())
    val valueEndPosition = buffer.position()
    val valueByteCount = valueEndPosition - valueBodyStart
    if (valueByteCount > 65_535) {
      throw EncodeException(fieldPath = "UserProperty.value", reason = """UTF-8 byte length ${valueByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(valueSizePosition)
    val valuePrefix = valueByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) valuePrefix.toShort() else swapBytes(valuePrefix.toShort()))
    buffer.position(valueEndPosition)
  }

  override fun sizeHint(`value`: MqttV5Property.UserProperty, context: EncodeContext): Int = 5 + value.key.length + value.value.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val keyPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val keyPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val keyPrefix = ((keyPrefixB0 shl 8) or keyPrefixB1).toUInt()
    if (keyPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + keyPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + keyPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val valuePrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val valuePrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val valuePrefix = ((valuePrefixB0 shl 8) or valuePrefixB1).toUInt()
    if (valuePrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + valuePrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + valuePrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
