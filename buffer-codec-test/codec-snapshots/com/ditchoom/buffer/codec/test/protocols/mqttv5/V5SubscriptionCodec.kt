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

public object V5SubscriptionCodec : BoundedCodec<V5Subscription>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(3.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: V5Subscription, context: EncodeContext): WireSize = WireSize.exact(3.bytes) + WireSize.text(value.topicFilter.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): V5Subscription {
    val topicFilterPrefixRaw = buffer.readShort()
    val topicFilterPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicFilterPrefixRaw else swapBytes(topicFilterPrefixRaw)).toUShort().toUInt()
    val topicFilterLength = topicFilterPrefix.toInt()
    val topicFilter = buffer.readText(topicFilterLength, context.textPolicy())
    val subscriptionOptions = V5SubscriptionOptions(buffer.readUByte())
    return V5Subscription(topicFilter = topicFilter, subscriptionOptions = subscriptionOptions)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: V5Subscription,
    context: EncodeContext,
  ) {
    val topicFilterSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val topicFilterBodyStart = buffer.position()
    buffer.writeText(value.topicFilter, context.textPolicy())
    val topicFilterEndPosition = buffer.position()
    val topicFilterByteCount = topicFilterEndPosition - topicFilterBodyStart
    if (topicFilterByteCount > 65_535) {
      throw EncodeException(fieldPath = "V5Subscription.topicFilter", reason = """UTF-8 byte length ${topicFilterByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(topicFilterSizePosition)
    val topicFilterPrefix = topicFilterByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicFilterPrefix.toShort() else swapBytes(topicFilterPrefix.toShort()))
    buffer.position(topicFilterEndPosition)
    buffer.writeUByte(value.subscriptionOptions.raw)
  }

  override fun sizeHint(`value`: V5Subscription, context: EncodeContext): Int = 3 + value.topicFilter.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val topicFilterPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val topicFilterPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val topicFilterPrefix = ((topicFilterPrefixB0 shl 8) or topicFilterPrefixB1).toUInt()
    if (topicFilterPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + topicFilterPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + topicFilterPrefix.toInt()
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    return FrameSize.declared(0, __offset.toLong())
  }
}
