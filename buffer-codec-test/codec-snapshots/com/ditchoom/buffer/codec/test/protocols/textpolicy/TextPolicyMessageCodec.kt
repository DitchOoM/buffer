package com.ditchoom.buffer.codec.test.protocols.textpolicy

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
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object TextPolicyMessageCodec : BoundedCodec<TextPolicyMessage>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(6.bytes) + WireSize.atMost(65_535.bytes) + WireSize.atMost(65_535.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: TextPolicyMessage, context: EncodeContext): WireSize = WireSize.exact(6.bytes) + WireSize.text(value.topic.length, Utf8.Strict) + WireSize.text(value.note.length, LenientHolder.policy) + WireSize.text(value.payload.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): TextPolicyMessage {
    val topicPrefixRaw = buffer.readShort()
    val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
    val topicLength = topicPrefix.toInt()
    val topic = buffer.readText(topicLength, Utf8.Strict)
    val notePrefixRaw = buffer.readShort()
    val notePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) notePrefixRaw else swapBytes(notePrefixRaw)).toUShort().toUInt()
    val noteLength = notePrefix.toInt()
    val note = buffer.readText(noteLength, LenientHolder.policy)
    val payloadPrefixRaw = buffer.readShort()
    val payloadPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) payloadPrefixRaw else swapBytes(payloadPrefixRaw)).toUShort().toUInt()
    val payloadLength = payloadPrefix.toInt()
    val payload = buffer.readText(payloadLength, context.textPolicy())
    return TextPolicyMessage(topic = topic, note = note, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: TextPolicyMessage,
    context: EncodeContext,
  ) {
    val topicSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val topicBodyStart = buffer.position()
    buffer.writeText(value.topic, Utf8.Strict)
    val topicEndPosition = buffer.position()
    val topicByteCount = topicEndPosition - topicBodyStart
    if (topicByteCount > 65_535) {
      throw EncodeException(fieldPath = "TextPolicyMessage.topic", reason = """UTF-8 byte length ${topicByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(topicSizePosition)
    val topicPrefix = topicByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefix.toShort() else swapBytes(topicPrefix.toShort()))
    buffer.position(topicEndPosition)
    val noteSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val noteBodyStart = buffer.position()
    buffer.writeText(value.note, LenientHolder.policy)
    val noteEndPosition = buffer.position()
    val noteByteCount = noteEndPosition - noteBodyStart
    if (noteByteCount > 65_535) {
      throw EncodeException(fieldPath = "TextPolicyMessage.note", reason = """UTF-8 byte length ${noteByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(noteSizePosition)
    val notePrefix = noteByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) notePrefix.toShort() else swapBytes(notePrefix.toShort()))
    buffer.position(noteEndPosition)
    val payloadSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val payloadBodyStart = buffer.position()
    buffer.writeText(value.payload, context.textPolicy())
    val payloadEndPosition = buffer.position()
    val payloadByteCount = payloadEndPosition - payloadBodyStart
    if (payloadByteCount > 65_535) {
      throw EncodeException(fieldPath = "TextPolicyMessage.payload", reason = """UTF-8 byte length ${payloadByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(payloadSizePosition)
    val payloadPrefix = payloadByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) payloadPrefix.toShort() else swapBytes(payloadPrefix.toShort()))
    buffer.position(payloadEndPosition)
  }

  override fun sizeHint(`value`: TextPolicyMessage, context: EncodeContext): Int = 6 + value.topic.length + value.note.length + value.payload.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val topicPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val topicPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val topicPrefix = ((topicPrefixB0 shl 8) or topicPrefixB1).toUInt()
    if (topicPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + topicPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + topicPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val notePrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val notePrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val notePrefix = ((notePrefixB0 shl 8) or notePrefixB1).toUInt()
    if (notePrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + notePrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + notePrefix.toInt()
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val payloadPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val payloadPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val payloadPrefix = ((payloadPrefixB0 shl 8) or payloadPrefixB1).toUInt()
    if (payloadPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + payloadPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + payloadPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
