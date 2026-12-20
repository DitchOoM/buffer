package com.ditchoom.buffer.codec.test.protocols.mqttv5.unsuback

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

public object V5UnsubAckReasonCodeCodec : BoundedCodec<V5UnsubAckReasonCode>, FrameDetector {
  override val wireSize: WireSize =
      V5UnsubAckReasonCodeSuccessCodec.wireSize.or(V5UnsubAckReasonCodeNoSubscriptionExistedCodec.wireSize).or(V5UnsubAckReasonCodeUnspecifiedErrorCodec.wireSize).or(V5UnsubAckReasonCodeImplementationSpecificErrorCodec.wireSize).or(V5UnsubAckReasonCodeNotAuthorizedCodec.wireSize).or(V5UnsubAckReasonCodeTopicFilterInvalidCodec.wireSize).or(V5UnsubAckReasonCodePacketIdentifierInUseCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 7

  override fun wireSize(`value`: V5UnsubAckReasonCode, context: EncodeContext): WireSize = when (value) {
    is V5UnsubAckReasonCode.Success -> V5UnsubAckReasonCodeSuccessCodec.wireSize(value, context)
    is V5UnsubAckReasonCode.NoSubscriptionExisted -> V5UnsubAckReasonCodeNoSubscriptionExistedCodec.wireSize(value, context)
    is V5UnsubAckReasonCode.UnspecifiedError -> V5UnsubAckReasonCodeUnspecifiedErrorCodec.wireSize(value, context)
    is V5UnsubAckReasonCode.ImplementationSpecificError -> V5UnsubAckReasonCodeImplementationSpecificErrorCodec.wireSize(value, context)
    is V5UnsubAckReasonCode.NotAuthorized -> V5UnsubAckReasonCodeNotAuthorizedCodec.wireSize(value, context)
    is V5UnsubAckReasonCode.TopicFilterInvalid -> V5UnsubAckReasonCodeTopicFilterInvalidCodec.wireSize(value, context)
    is V5UnsubAckReasonCode.PacketIdentifierInUse -> V5UnsubAckReasonCodePacketIdentifierInUseCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 17
    2 -> 128
    3 -> 131
    4 -> 135
    5 -> 143
    6 -> 145
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 17, 128, 131, 135, 143, 145 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = V5UnsubAckReasonCodeRaw((firstByte and 0xFF).toUByte()).id

  override fun decode(buffer: ReadBuffer, context: DecodeContext): V5UnsubAckReasonCode {
    val discriminatorPosition = buffer.position()
    val __discriminator = V5UnsubAckReasonCodeRawCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5UnsubAckReasonCodeSuccessCodec.decode(buffer, context)
      17 -> V5UnsubAckReasonCodeNoSubscriptionExistedCodec.decode(buffer, context)
      128 -> V5UnsubAckReasonCodeUnspecifiedErrorCodec.decode(buffer, context)
      131 -> V5UnsubAckReasonCodeImplementationSpecificErrorCodec.decode(buffer, context)
      135 -> V5UnsubAckReasonCodeNotAuthorizedCodec.decode(buffer, context)
      143 -> V5UnsubAckReasonCodeTopicFilterInvalidCodec.decode(buffer, context)
      145 -> V5UnsubAckReasonCodePacketIdentifierInUseCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "V5UnsubAckReasonCode.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 17, 128, 131, 135, 143, 145}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: V5UnsubAckReasonCode,
    context: EncodeContext,
  ) {
    when (value) {
      is V5UnsubAckReasonCode.Success -> V5UnsubAckReasonCodeSuccessCodec.encode(buffer, value, context)
      is V5UnsubAckReasonCode.NoSubscriptionExisted -> V5UnsubAckReasonCodeNoSubscriptionExistedCodec.encode(buffer, value, context)
      is V5UnsubAckReasonCode.UnspecifiedError -> V5UnsubAckReasonCodeUnspecifiedErrorCodec.encode(buffer, value, context)
      is V5UnsubAckReasonCode.ImplementationSpecificError -> V5UnsubAckReasonCodeImplementationSpecificErrorCodec.encode(buffer, value, context)
      is V5UnsubAckReasonCode.NotAuthorized -> V5UnsubAckReasonCodeNotAuthorizedCodec.encode(buffer, value, context)
      is V5UnsubAckReasonCode.TopicFilterInvalid -> V5UnsubAckReasonCodeTopicFilterInvalidCodec.encode(buffer, value, context)
      is V5UnsubAckReasonCode.PacketIdentifierInUse -> V5UnsubAckReasonCodePacketIdentifierInUseCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: V5UnsubAckReasonCode, context: EncodeContext): Int = when (value) {
    is V5UnsubAckReasonCode.Success -> V5UnsubAckReasonCodeSuccessCodec.sizeHint(value, context)
    is V5UnsubAckReasonCode.NoSubscriptionExisted -> V5UnsubAckReasonCodeNoSubscriptionExistedCodec.sizeHint(value, context)
    is V5UnsubAckReasonCode.UnspecifiedError -> V5UnsubAckReasonCodeUnspecifiedErrorCodec.sizeHint(value, context)
    is V5UnsubAckReasonCode.ImplementationSpecificError -> V5UnsubAckReasonCodeImplementationSpecificErrorCodec.sizeHint(value, context)
    is V5UnsubAckReasonCode.NotAuthorized -> V5UnsubAckReasonCodeNotAuthorizedCodec.sizeHint(value, context)
    is V5UnsubAckReasonCode.TopicFilterInvalid -> V5UnsubAckReasonCodeTopicFilterInvalidCodec.sizeHint(value, context)
    is V5UnsubAckReasonCode.PacketIdentifierInUse -> V5UnsubAckReasonCodePacketIdentifierInUseCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = V5UnsubAckReasonCodeRaw(__discRaw)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5UnsubAckReasonCodeSuccessCodec.frameSize(stream, baseOffset)
      17 -> V5UnsubAckReasonCodeNoSubscriptionExistedCodec.frameSize(stream, baseOffset)
      128 -> V5UnsubAckReasonCodeUnspecifiedErrorCodec.frameSize(stream, baseOffset)
      131 -> V5UnsubAckReasonCodeImplementationSpecificErrorCodec.frameSize(stream, baseOffset)
      135 -> V5UnsubAckReasonCodeNotAuthorizedCodec.frameSize(stream, baseOffset)
      143 -> V5UnsubAckReasonCodeTopicFilterInvalidCodec.frameSize(stream, baseOffset)
      145 -> V5UnsubAckReasonCodePacketIdentifierInUseCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "V5UnsubAckReasonCode.discriminator", bufferPosition = baseOffset, expected = "one of {0, 17, 128, 131, 135, 143, 145}", actual = """${__dispatchValue}""")
      }
    }
  }
}
