package com.ditchoom.buffer.codec.test.protocols.mqttv5.suback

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

public object V5SubAckReasonCodeCodec : BoundedCodec<V5SubAckReasonCode>, FrameDetector {
  override val wireSize: WireSize =
      V5SubAckReasonCodeGrantedQoS0Codec.wireSize.or(V5SubAckReasonCodeGrantedQoS1Codec.wireSize).or(V5SubAckReasonCodeGrantedQoS2Codec.wireSize).or(V5SubAckReasonCodeUnspecifiedErrorCodec.wireSize).or(V5SubAckReasonCodeImplementationSpecificErrorCodec.wireSize).or(V5SubAckReasonCodeNotAuthorizedCodec.wireSize).or(V5SubAckReasonCodeTopicFilterInvalidCodec.wireSize).or(V5SubAckReasonCodePacketIdentifierInUseCodec.wireSize).or(V5SubAckReasonCodeQuotaExceededCodec.wireSize).or(V5SubAckReasonCodeSharedSubscriptionsNotSupportedCodec.wireSize).or(V5SubAckReasonCodeSubscriptionIdentifiersNotSupportedCodec.wireSize).or(V5SubAckReasonCodeWildcardSubscriptionsNotSupportedCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 12

  override fun wireSize(`value`: V5SubAckReasonCode, context: EncodeContext): WireSize = when (value) {
    is V5SubAckReasonCode.GrantedQoS0 -> V5SubAckReasonCodeGrantedQoS0Codec.wireSize(value, context)
    is V5SubAckReasonCode.GrantedQoS1 -> V5SubAckReasonCodeGrantedQoS1Codec.wireSize(value, context)
    is V5SubAckReasonCode.GrantedQoS2 -> V5SubAckReasonCodeGrantedQoS2Codec.wireSize(value, context)
    is V5SubAckReasonCode.UnspecifiedError -> V5SubAckReasonCodeUnspecifiedErrorCodec.wireSize(value, context)
    is V5SubAckReasonCode.ImplementationSpecificError -> V5SubAckReasonCodeImplementationSpecificErrorCodec.wireSize(value, context)
    is V5SubAckReasonCode.NotAuthorized -> V5SubAckReasonCodeNotAuthorizedCodec.wireSize(value, context)
    is V5SubAckReasonCode.TopicFilterInvalid -> V5SubAckReasonCodeTopicFilterInvalidCodec.wireSize(value, context)
    is V5SubAckReasonCode.PacketIdentifierInUse -> V5SubAckReasonCodePacketIdentifierInUseCodec.wireSize(value, context)
    is V5SubAckReasonCode.QuotaExceeded -> V5SubAckReasonCodeQuotaExceededCodec.wireSize(value, context)
    is V5SubAckReasonCode.SharedSubscriptionsNotSupported -> V5SubAckReasonCodeSharedSubscriptionsNotSupportedCodec.wireSize(value, context)
    is V5SubAckReasonCode.SubscriptionIdentifiersNotSupported -> V5SubAckReasonCodeSubscriptionIdentifiersNotSupportedCodec.wireSize(value, context)
    is V5SubAckReasonCode.WildcardSubscriptionsNotSupported -> V5SubAckReasonCodeWildcardSubscriptionsNotSupportedCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 1
    2 -> 2
    3 -> 128
    4 -> 131
    5 -> 135
    6 -> 143
    7 -> 145
    8 -> 151
    9 -> 158
    10 -> 161
    11 -> 162
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 1, 2, 128, 131, 135, 143, 145, 151, 158, 161, 162 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = V5SubAckReasonCodeRaw((firstByte and 0xFF).toUByte()).id

  override fun decode(buffer: ReadBuffer, context: DecodeContext): V5SubAckReasonCode {
    val discriminatorPosition = buffer.position()
    val __discriminator = V5SubAckReasonCodeRawCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5SubAckReasonCodeGrantedQoS0Codec.decode(buffer, context)
      1 -> V5SubAckReasonCodeGrantedQoS1Codec.decode(buffer, context)
      2 -> V5SubAckReasonCodeGrantedQoS2Codec.decode(buffer, context)
      128 -> V5SubAckReasonCodeUnspecifiedErrorCodec.decode(buffer, context)
      131 -> V5SubAckReasonCodeImplementationSpecificErrorCodec.decode(buffer, context)
      135 -> V5SubAckReasonCodeNotAuthorizedCodec.decode(buffer, context)
      143 -> V5SubAckReasonCodeTopicFilterInvalidCodec.decode(buffer, context)
      145 -> V5SubAckReasonCodePacketIdentifierInUseCodec.decode(buffer, context)
      151 -> V5SubAckReasonCodeQuotaExceededCodec.decode(buffer, context)
      158 -> V5SubAckReasonCodeSharedSubscriptionsNotSupportedCodec.decode(buffer, context)
      161 -> V5SubAckReasonCodeSubscriptionIdentifiersNotSupportedCodec.decode(buffer, context)
      162 -> V5SubAckReasonCodeWildcardSubscriptionsNotSupportedCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "V5SubAckReasonCode.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 1, 2, 128, 131, 135, 143, 145, 151, 158, 161, 162}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: V5SubAckReasonCode,
    context: EncodeContext,
  ) {
    when (value) {
      is V5SubAckReasonCode.GrantedQoS0 -> V5SubAckReasonCodeGrantedQoS0Codec.encode(buffer, value, context)
      is V5SubAckReasonCode.GrantedQoS1 -> V5SubAckReasonCodeGrantedQoS1Codec.encode(buffer, value, context)
      is V5SubAckReasonCode.GrantedQoS2 -> V5SubAckReasonCodeGrantedQoS2Codec.encode(buffer, value, context)
      is V5SubAckReasonCode.UnspecifiedError -> V5SubAckReasonCodeUnspecifiedErrorCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.ImplementationSpecificError -> V5SubAckReasonCodeImplementationSpecificErrorCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.NotAuthorized -> V5SubAckReasonCodeNotAuthorizedCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.TopicFilterInvalid -> V5SubAckReasonCodeTopicFilterInvalidCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.PacketIdentifierInUse -> V5SubAckReasonCodePacketIdentifierInUseCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.QuotaExceeded -> V5SubAckReasonCodeQuotaExceededCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.SharedSubscriptionsNotSupported -> V5SubAckReasonCodeSharedSubscriptionsNotSupportedCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.SubscriptionIdentifiersNotSupported -> V5SubAckReasonCodeSubscriptionIdentifiersNotSupportedCodec.encode(buffer, value, context)
      is V5SubAckReasonCode.WildcardSubscriptionsNotSupported -> V5SubAckReasonCodeWildcardSubscriptionsNotSupportedCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: V5SubAckReasonCode, context: EncodeContext): Int = when (value) {
    is V5SubAckReasonCode.GrantedQoS0 -> V5SubAckReasonCodeGrantedQoS0Codec.sizeHint(value, context)
    is V5SubAckReasonCode.GrantedQoS1 -> V5SubAckReasonCodeGrantedQoS1Codec.sizeHint(value, context)
    is V5SubAckReasonCode.GrantedQoS2 -> V5SubAckReasonCodeGrantedQoS2Codec.sizeHint(value, context)
    is V5SubAckReasonCode.UnspecifiedError -> V5SubAckReasonCodeUnspecifiedErrorCodec.sizeHint(value, context)
    is V5SubAckReasonCode.ImplementationSpecificError -> V5SubAckReasonCodeImplementationSpecificErrorCodec.sizeHint(value, context)
    is V5SubAckReasonCode.NotAuthorized -> V5SubAckReasonCodeNotAuthorizedCodec.sizeHint(value, context)
    is V5SubAckReasonCode.TopicFilterInvalid -> V5SubAckReasonCodeTopicFilterInvalidCodec.sizeHint(value, context)
    is V5SubAckReasonCode.PacketIdentifierInUse -> V5SubAckReasonCodePacketIdentifierInUseCodec.sizeHint(value, context)
    is V5SubAckReasonCode.QuotaExceeded -> V5SubAckReasonCodeQuotaExceededCodec.sizeHint(value, context)
    is V5SubAckReasonCode.SharedSubscriptionsNotSupported -> V5SubAckReasonCodeSharedSubscriptionsNotSupportedCodec.sizeHint(value, context)
    is V5SubAckReasonCode.SubscriptionIdentifiersNotSupported -> V5SubAckReasonCodeSubscriptionIdentifiersNotSupportedCodec.sizeHint(value, context)
    is V5SubAckReasonCode.WildcardSubscriptionsNotSupported -> V5SubAckReasonCodeWildcardSubscriptionsNotSupportedCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = V5SubAckReasonCodeRaw(__discRaw)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5SubAckReasonCodeGrantedQoS0Codec.frameSize(stream, baseOffset)
      1 -> V5SubAckReasonCodeGrantedQoS1Codec.frameSize(stream, baseOffset)
      2 -> V5SubAckReasonCodeGrantedQoS2Codec.frameSize(stream, baseOffset)
      128 -> V5SubAckReasonCodeUnspecifiedErrorCodec.frameSize(stream, baseOffset)
      131 -> V5SubAckReasonCodeImplementationSpecificErrorCodec.frameSize(stream, baseOffset)
      135 -> V5SubAckReasonCodeNotAuthorizedCodec.frameSize(stream, baseOffset)
      143 -> V5SubAckReasonCodeTopicFilterInvalidCodec.frameSize(stream, baseOffset)
      145 -> V5SubAckReasonCodePacketIdentifierInUseCodec.frameSize(stream, baseOffset)
      151 -> V5SubAckReasonCodeQuotaExceededCodec.frameSize(stream, baseOffset)
      158 -> V5SubAckReasonCodeSharedSubscriptionsNotSupportedCodec.frameSize(stream, baseOffset)
      161 -> V5SubAckReasonCodeSubscriptionIdentifiersNotSupportedCodec.frameSize(stream, baseOffset)
      162 -> V5SubAckReasonCodeWildcardSubscriptionsNotSupportedCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "V5SubAckReasonCode.discriminator", bufferPosition = baseOffset, expected = "one of {0, 1, 2, 128, 131, 135, 143, 145, 151, 158, 161, 162}", actual = """${__dispatchValue}""")
      }
    }
  }
}
