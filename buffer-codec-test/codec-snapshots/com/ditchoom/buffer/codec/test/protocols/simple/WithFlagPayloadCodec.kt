package com.ditchoom.buffer.codec.test.protocols.simple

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
import kotlin.String

public object WithFlagPayloadCodec : Codec<WithFlagPayload> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): WithFlagPayload {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val flags = SmallFlags(buffer.readUByte())
    val payload: String? = if (flags.want) {
      val payloadPrefixRaw = buffer.readShort()
      val payloadPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) payloadPrefixRaw else swapBytes(payloadPrefixRaw)).toUShort().toUInt()
      val payloadLength = payloadPrefix.toInt()
      buffer.readText(payloadLength, __textPolicy)
    } else {
      null
    }
    return WithFlagPayload(flags = flags, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WithFlagPayload,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    buffer.writeUByte(value.flags.raw)
    if (value.flags.want) {
      val payloadValue = value.payload ?: throw EncodeException(fieldPath = "WithFlagPayload.payload", reason = "@When(\"flags.want\") predicate is true but field is null")
      val payloadSizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val payloadBodyStart = buffer.position()
      buffer.writeText(payloadValue, __textPolicy)
      val payloadEndPosition = buffer.position()
      val payloadByteCount = payloadEndPosition - payloadBodyStart
      if (payloadByteCount > 65_535) {
        throw EncodeException(fieldPath = "WithFlagPayload.payload", reason = """UTF-8 byte length ${payloadByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      buffer.position(payloadSizePosition)
      val payloadPrefix = payloadByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) payloadPrefix.toShort() else swapBytes(payloadPrefix.toShort()))
      buffer.position(payloadEndPosition)
    }
  }

  override fun wireSize(`value`: WithFlagPayload, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: WithFlagPayload, context: EncodeContext): Int = 1

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return PeekResult.NeedsMoreData
    val flagsRaw = stream.peekByte(baseOffset + __offset).toUByte()
    val flags = SmallFlags(flagsRaw)
    __offset += 1
    if (flags.want) {
      if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
      val payloadPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
      val payloadPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
      val payloadPrefix = ((payloadPrefixB0 shl 8) or payloadPrefixB1).toUInt()
      if (payloadPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
        throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + payloadPrefix.toLong(), maxBytes = Int.MAX_VALUE)
      }
      __offset += 2 + payloadPrefix.toInt()
    }
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
