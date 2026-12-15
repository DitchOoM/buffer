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

public object MqttV5PropertyAssignedClientIdentifierCodec : BoundedCodec<MqttV5Property.AssignedClientIdentifier>,
    FrameDetector {
  override val wireSize: WireSize = WireSize.exact(3.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: MqttV5Property.AssignedClientIdentifier, context: EncodeContext): WireSize = WireSize.exact(3.bytes) + WireSize.text(value.value.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Property.AssignedClientIdentifier {
    val id = MqttV5PropertyId(buffer.readUByte())
    val valuePrefixRaw = buffer.readShort()
    val valuePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) valuePrefixRaw else swapBytes(valuePrefixRaw)).toUShort().toUInt()
    val valueLength = valuePrefix.toInt()
    val value = buffer.readText(valueLength, context.textPolicy())
    return MqttV5Property.AssignedClientIdentifier(id = id, value = value)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttV5Property.AssignedClientIdentifier,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.id.raw)
    val valueSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val valueBodyStart = buffer.position()
    buffer.writeText(value.value, context.textPolicy())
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

  override fun sizeHint(`value`: MqttV5Property.AssignedClientIdentifier, context: EncodeContext): Int = 3 + value.value.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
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
