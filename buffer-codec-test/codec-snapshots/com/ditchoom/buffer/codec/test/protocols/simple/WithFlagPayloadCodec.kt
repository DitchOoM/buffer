package com.ditchoom.buffer.codec.test.protocols.simple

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
import kotlin.String

public object WithFlagPayloadCodec : BoundedCodec<WithFlagPayload>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + (WireSize.exact(2.bytes) + WireSize.atMost(65_535.bytes)).or(WireSize.exact(0.bytes))

  override fun wireSize(`value`: WithFlagPayload, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + value.payload.let { __present -> if (__present == null) WireSize.exact(0.bytes) else WireSize.exact(2.bytes) + WireSize.text(__present.length, Utf8.Strict) }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WithFlagPayload {
    val flags = SmallFlags(buffer.readUByte())
    val payload: String? = if (flags.want) {
      val payloadPrefixRaw = buffer.readShort()
      val payloadPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) payloadPrefixRaw else swapBytes(payloadPrefixRaw)).toUShort().toUInt()
      val payloadLength = payloadPrefix.toInt()
      buffer.readText(payloadLength, context.textPolicy())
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
    buffer.writeUByte(value.flags.raw)
    if (value.flags.want) {
      val payloadValue = value.payload ?: throw EncodeException(fieldPath = "WithFlagPayload.payload", reason = "@When(\"flags.want\") predicate is true but field is null")
      val payloadSizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val payloadBodyStart = buffer.position()
      buffer.writeText(payloadValue, context.textPolicy())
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

  override fun sizeHint(`value`: WithFlagPayload, context: EncodeContext): Int = 1

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    val flagsRaw = stream.peekByte(baseOffset + __offset).toUByte()
    val flags = SmallFlags(flagsRaw)
    __offset += 1
    if (flags.want) {
      if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
      val payloadPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
      val payloadPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
      val payloadPrefix = ((payloadPrefixB0 shl 8) or payloadPrefixB1).toUInt()
      if (payloadPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
        throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + payloadPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
      }
      __offset += 2 + payloadPrefix.toInt()
    }
    return FrameSize.declared(0, __offset.toLong())
  }
}
