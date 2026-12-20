package com.ditchoom.buffer.codec.test.protocols.mqttv5.puback

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public object V5PubAckReasonCodeCodec : BoundedCodec<V5PubAckReasonCode>, FrameDetector {
  override val wireSize: WireSize =
      V5PubAckReasonCodeSuccessCodec.wireSize.or(V5PubAckReasonCodeNoMatchingSubscribersCodec.wireSize).or(V5PubAckReasonCodeUnspecifiedErrorCodec.wireSize).or(V5PubAckReasonCodeImplementationSpecificErrorCodec.wireSize).or(V5PubAckReasonCodeNotAuthorizedCodec.wireSize).or(V5PubAckReasonCodeTopicNameInvalidCodec.wireSize).or(V5PubAckReasonCodePacketIdentifierInUseCodec.wireSize).or(V5PubAckReasonCodePacketIdentifierNotFoundCodec.wireSize).or(V5PubAckReasonCodeQuotaExceededCodec.wireSize).or(V5PubAckReasonCodePayloadFormatInvalidCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 10

  override fun wireSize(`value`: V5PubAckReasonCode, context: EncodeContext): WireSize = when (value) {
    is V5PubAckReasonCode.Success -> V5PubAckReasonCodeSuccessCodec.wireSize(value, context)
    is V5PubAckReasonCode.NoMatchingSubscribers -> V5PubAckReasonCodeNoMatchingSubscribersCodec.wireSize(value, context)
    is V5PubAckReasonCode.UnspecifiedError -> V5PubAckReasonCodeUnspecifiedErrorCodec.wireSize(value, context)
    is V5PubAckReasonCode.ImplementationSpecificError -> V5PubAckReasonCodeImplementationSpecificErrorCodec.wireSize(value, context)
    is V5PubAckReasonCode.NotAuthorized -> V5PubAckReasonCodeNotAuthorizedCodec.wireSize(value, context)
    is V5PubAckReasonCode.TopicNameInvalid -> V5PubAckReasonCodeTopicNameInvalidCodec.wireSize(value, context)
    is V5PubAckReasonCode.PacketIdentifierInUse -> V5PubAckReasonCodePacketIdentifierInUseCodec.wireSize(value, context)
    is V5PubAckReasonCode.PacketIdentifierNotFound -> V5PubAckReasonCodePacketIdentifierNotFoundCodec.wireSize(value, context)
    is V5PubAckReasonCode.QuotaExceeded -> V5PubAckReasonCodeQuotaExceededCodec.wireSize(value, context)
    is V5PubAckReasonCode.PayloadFormatInvalid -> V5PubAckReasonCodePayloadFormatInvalidCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 16
    2 -> 128
    3 -> 131
    4 -> 135
    5 -> 144
    6 -> 145
    7 -> 146
    8 -> 151
    9 -> 153
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 16, 128, 131, 135, 144, 145, 146, 151, 153 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = V5PubAckReasonCodeRaw((firstByte and 0xFF).toUByte()).id

  override fun decode(buffer: ReadBuffer, context: DecodeContext): V5PubAckReasonCode {
    val discriminatorPosition = buffer.position()
    val __discriminator = V5PubAckReasonCodeRawCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5PubAckReasonCodeSuccessCodec.decode(buffer, context)
      16 -> V5PubAckReasonCodeNoMatchingSubscribersCodec.decode(buffer, context)
      128 -> V5PubAckReasonCodeUnspecifiedErrorCodec.decode(buffer, context)
      131 -> V5PubAckReasonCodeImplementationSpecificErrorCodec.decode(buffer, context)
      135 -> V5PubAckReasonCodeNotAuthorizedCodec.decode(buffer, context)
      144 -> V5PubAckReasonCodeTopicNameInvalidCodec.decode(buffer, context)
      145 -> V5PubAckReasonCodePacketIdentifierInUseCodec.decode(buffer, context)
      146 -> V5PubAckReasonCodePacketIdentifierNotFoundCodec.decode(buffer, context)
      151 -> V5PubAckReasonCodeQuotaExceededCodec.decode(buffer, context)
      153 -> V5PubAckReasonCodePayloadFormatInvalidCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "V5PubAckReasonCode.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 16, 128, 131, 135, 144, 145, 146, 151, 153}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: V5PubAckReasonCode,
    context: EncodeContext,
  ) {
    when (value) {
      is V5PubAckReasonCode.Success -> V5PubAckReasonCodeSuccessCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.NoMatchingSubscribers -> V5PubAckReasonCodeNoMatchingSubscribersCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.UnspecifiedError -> V5PubAckReasonCodeUnspecifiedErrorCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.ImplementationSpecificError -> V5PubAckReasonCodeImplementationSpecificErrorCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.NotAuthorized -> V5PubAckReasonCodeNotAuthorizedCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.TopicNameInvalid -> V5PubAckReasonCodeTopicNameInvalidCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.PacketIdentifierInUse -> V5PubAckReasonCodePacketIdentifierInUseCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.PacketIdentifierNotFound -> V5PubAckReasonCodePacketIdentifierNotFoundCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.QuotaExceeded -> V5PubAckReasonCodeQuotaExceededCodec.encode(buffer, value, context)
      is V5PubAckReasonCode.PayloadFormatInvalid -> V5PubAckReasonCodePayloadFormatInvalidCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: V5PubAckReasonCode, context: EncodeContext): Int = when (value) {
    is V5PubAckReasonCode.Success -> V5PubAckReasonCodeSuccessCodec.sizeHint(value, context)
    is V5PubAckReasonCode.NoMatchingSubscribers -> V5PubAckReasonCodeNoMatchingSubscribersCodec.sizeHint(value, context)
    is V5PubAckReasonCode.UnspecifiedError -> V5PubAckReasonCodeUnspecifiedErrorCodec.sizeHint(value, context)
    is V5PubAckReasonCode.ImplementationSpecificError -> V5PubAckReasonCodeImplementationSpecificErrorCodec.sizeHint(value, context)
    is V5PubAckReasonCode.NotAuthorized -> V5PubAckReasonCodeNotAuthorizedCodec.sizeHint(value, context)
    is V5PubAckReasonCode.TopicNameInvalid -> V5PubAckReasonCodeTopicNameInvalidCodec.sizeHint(value, context)
    is V5PubAckReasonCode.PacketIdentifierInUse -> V5PubAckReasonCodePacketIdentifierInUseCodec.sizeHint(value, context)
    is V5PubAckReasonCode.PacketIdentifierNotFound -> V5PubAckReasonCodePacketIdentifierNotFoundCodec.sizeHint(value, context)
    is V5PubAckReasonCode.QuotaExceeded -> V5PubAckReasonCodeQuotaExceededCodec.sizeHint(value, context)
    is V5PubAckReasonCode.PayloadFormatInvalid -> V5PubAckReasonCodePayloadFormatInvalidCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = V5PubAckReasonCodeRaw(__discRaw)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5PubAckReasonCodeSuccessCodec.frameSize(stream, baseOffset)
      16 -> V5PubAckReasonCodeNoMatchingSubscribersCodec.frameSize(stream, baseOffset)
      128 -> V5PubAckReasonCodeUnspecifiedErrorCodec.frameSize(stream, baseOffset)
      131 -> V5PubAckReasonCodeImplementationSpecificErrorCodec.frameSize(stream, baseOffset)
      135 -> V5PubAckReasonCodeNotAuthorizedCodec.frameSize(stream, baseOffset)
      144 -> V5PubAckReasonCodeTopicNameInvalidCodec.frameSize(stream, baseOffset)
      145 -> V5PubAckReasonCodePacketIdentifierInUseCodec.frameSize(stream, baseOffset)
      146 -> V5PubAckReasonCodePacketIdentifierNotFoundCodec.frameSize(stream, baseOffset)
      151 -> V5PubAckReasonCodeQuotaExceededCodec.frameSize(stream, baseOffset)
      153 -> V5PubAckReasonCodePayloadFormatInvalidCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "V5PubAckReasonCode.discriminator", bufferPosition = baseOffset, expected = "one of {0, 16, 128, 131, 135, 144, 145, 146, 151, 153}", actual = """${__dispatchValue}""")
      }
    }
  }
}
