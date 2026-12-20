package com.ditchoom.buffer.codec.test.protocols.mqttv5

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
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

public object MqttV5PropertyCodec : Codec<MqttV5Property>, FrameDetector {
  override val wireSize: WireSize =
      MqttV5PropertyPayloadFormatIndicatorCodec.wireSize.or(MqttV5PropertyMessageExpiryIntervalCodec.wireSize).or(MqttV5PropertyContentTypeCodec.wireSize).or(MqttV5PropertyResponseTopicCodec.wireSize).or(MqttV5PropertyCorrelationDataCodec.wireSize).or(MqttV5PropertySubscriptionIdentifierCodec.wireSize).or(MqttV5PropertySessionExpiryIntervalCodec.wireSize).or(MqttV5PropertyAssignedClientIdentifierCodec.wireSize).or(MqttV5PropertyServerKeepAliveCodec.wireSize).or(MqttV5PropertyAuthenticationMethodCodec.wireSize).or(MqttV5PropertyAuthenticationDataCodec.wireSize).or(MqttV5PropertyRequestProblemInformationCodec.wireSize).or(MqttV5PropertyWillDelayIntervalCodec.wireSize).or(MqttV5PropertyRequestResponseInformationCodec.wireSize).or(MqttV5PropertyResponseInformationCodec.wireSize).or(MqttV5PropertyServerReferenceCodec.wireSize).or(MqttV5PropertyReasonStringCodec.wireSize).or(MqttV5PropertyReceiveMaximumCodec.wireSize).or(MqttV5PropertyTopicAliasMaximumCodec.wireSize).or(MqttV5PropertyTopicAliasCodec.wireSize).or(MqttV5PropertyMaximumQoSCodec.wireSize).or(MqttV5PropertyRetainAvailableCodec.wireSize).or(MqttV5PropertyUserPropertyCodec.wireSize).or(MqttV5PropertyMaximumPacketSizeCodec.wireSize).or(MqttV5PropertyWildcardSubscriptionAvailableCodec.wireSize).or(MqttV5PropertySubscriptionIdentifiersAvailableCodec.wireSize).or(MqttV5PropertySharedSubscriptionAvailableCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 27

  override fun wireSize(`value`: MqttV5Property, context: EncodeContext): WireSize = when (value) {
    is MqttV5Property.PayloadFormatIndicator -> MqttV5PropertyPayloadFormatIndicatorCodec.wireSize(value, context)
    is MqttV5Property.MessageExpiryInterval -> MqttV5PropertyMessageExpiryIntervalCodec.wireSize(value, context)
    is MqttV5Property.ContentType -> MqttV5PropertyContentTypeCodec.wireSize(value, context)
    is MqttV5Property.ResponseTopic -> MqttV5PropertyResponseTopicCodec.wireSize(value, context)
    is MqttV5Property.CorrelationData -> MqttV5PropertyCorrelationDataCodec.wireSize(value, context)
    is MqttV5Property.SubscriptionIdentifier -> MqttV5PropertySubscriptionIdentifierCodec.wireSize(value, context)
    is MqttV5Property.SessionExpiryInterval -> MqttV5PropertySessionExpiryIntervalCodec.wireSize(value, context)
    is MqttV5Property.AssignedClientIdentifier -> MqttV5PropertyAssignedClientIdentifierCodec.wireSize(value, context)
    is MqttV5Property.ServerKeepAlive -> MqttV5PropertyServerKeepAliveCodec.wireSize(value, context)
    is MqttV5Property.AuthenticationMethod -> MqttV5PropertyAuthenticationMethodCodec.wireSize(value, context)
    is MqttV5Property.AuthenticationData -> MqttV5PropertyAuthenticationDataCodec.wireSize(value, context)
    is MqttV5Property.RequestProblemInformation -> MqttV5PropertyRequestProblemInformationCodec.wireSize(value, context)
    is MqttV5Property.WillDelayInterval -> MqttV5PropertyWillDelayIntervalCodec.wireSize(value, context)
    is MqttV5Property.RequestResponseInformation -> MqttV5PropertyRequestResponseInformationCodec.wireSize(value, context)
    is MqttV5Property.ResponseInformation -> MqttV5PropertyResponseInformationCodec.wireSize(value, context)
    is MqttV5Property.ServerReference -> MqttV5PropertyServerReferenceCodec.wireSize(value, context)
    is MqttV5Property.ReasonString -> MqttV5PropertyReasonStringCodec.wireSize(value, context)
    is MqttV5Property.ReceiveMaximum -> MqttV5PropertyReceiveMaximumCodec.wireSize(value, context)
    is MqttV5Property.TopicAliasMaximum -> MqttV5PropertyTopicAliasMaximumCodec.wireSize(value, context)
    is MqttV5Property.TopicAlias -> MqttV5PropertyTopicAliasCodec.wireSize(value, context)
    is MqttV5Property.MaximumQoS -> MqttV5PropertyMaximumQoSCodec.wireSize(value, context)
    is MqttV5Property.RetainAvailable -> MqttV5PropertyRetainAvailableCodec.wireSize(value, context)
    is MqttV5Property.UserProperty -> MqttV5PropertyUserPropertyCodec.wireSize(value, context)
    is MqttV5Property.MaximumPacketSize -> MqttV5PropertyMaximumPacketSizeCodec.wireSize(value, context)
    is MqttV5Property.WildcardSubscriptionAvailable -> MqttV5PropertyWildcardSubscriptionAvailableCodec.wireSize(value, context)
    is MqttV5Property.SubscriptionIdentifiersAvailable -> MqttV5PropertySubscriptionIdentifiersAvailableCodec.wireSize(value, context)
    is MqttV5Property.SharedSubscriptionAvailable -> MqttV5PropertySharedSubscriptionAvailableCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 1
    1 -> 2
    2 -> 3
    3 -> 8
    4 -> 9
    5 -> 11
    6 -> 17
    7 -> 18
    8 -> 19
    9 -> 21
    10 -> 22
    11 -> 23
    12 -> 24
    13 -> 25
    14 -> 26
    15 -> 28
    16 -> 31
    17 -> 33
    18 -> 34
    19 -> 35
    20 -> 36
    21 -> 37
    22 -> 38
    23 -> 39
    24 -> 40
    25 -> 41
    26 -> 42
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    1, 2, 3, 8, 9, 11, 17, 18, 19, 21, 22, 23, 24, 25, 26, 28, 31, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = MqttV5PropertyId((firstByte and 0xFF).toUByte()).id

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Property {
    val discriminatorPosition = buffer.position()
    val __discriminator = MqttV5PropertyIdCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      1 -> MqttV5PropertyPayloadFormatIndicatorCodec.decode(buffer, context)
      2 -> MqttV5PropertyMessageExpiryIntervalCodec.decode(buffer, context)
      3 -> MqttV5PropertyContentTypeCodec.decode(buffer, context)
      8 -> MqttV5PropertyResponseTopicCodec.decode(buffer, context)
      9 -> MqttV5PropertyCorrelationDataCodec.decode(buffer, context)
      11 -> MqttV5PropertySubscriptionIdentifierCodec.decode(buffer, context)
      17 -> MqttV5PropertySessionExpiryIntervalCodec.decode(buffer, context)
      18 -> MqttV5PropertyAssignedClientIdentifierCodec.decode(buffer, context)
      19 -> MqttV5PropertyServerKeepAliveCodec.decode(buffer, context)
      21 -> MqttV5PropertyAuthenticationMethodCodec.decode(buffer, context)
      22 -> MqttV5PropertyAuthenticationDataCodec.decode(buffer, context)
      23 -> MqttV5PropertyRequestProblemInformationCodec.decode(buffer, context)
      24 -> MqttV5PropertyWillDelayIntervalCodec.decode(buffer, context)
      25 -> MqttV5PropertyRequestResponseInformationCodec.decode(buffer, context)
      26 -> MqttV5PropertyResponseInformationCodec.decode(buffer, context)
      28 -> MqttV5PropertyServerReferenceCodec.decode(buffer, context)
      31 -> MqttV5PropertyReasonStringCodec.decode(buffer, context)
      33 -> MqttV5PropertyReceiveMaximumCodec.decode(buffer, context)
      34 -> MqttV5PropertyTopicAliasMaximumCodec.decode(buffer, context)
      35 -> MqttV5PropertyTopicAliasCodec.decode(buffer, context)
      36 -> MqttV5PropertyMaximumQoSCodec.decode(buffer, context)
      37 -> MqttV5PropertyRetainAvailableCodec.decode(buffer, context)
      38 -> MqttV5PropertyUserPropertyCodec.decode(buffer, context)
      39 -> MqttV5PropertyMaximumPacketSizeCodec.decode(buffer, context)
      40 -> MqttV5PropertyWildcardSubscriptionAvailableCodec.decode(buffer, context)
      41 -> MqttV5PropertySubscriptionIdentifiersAvailableCodec.decode(buffer, context)
      42 -> MqttV5PropertySharedSubscriptionAvailableCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "MqttV5Property.discriminator", bufferPosition = discriminatorPosition, expected = "one of {1, 2, 3, 8, 9, 11, 17, 18, 19, 21, 22, 23, 24, 25, 26, 28, 31, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttV5Property,
    context: EncodeContext,
  ) {
    when (value) {
      is MqttV5Property.PayloadFormatIndicator -> MqttV5PropertyPayloadFormatIndicatorCodec.encode(buffer, value, context)
      is MqttV5Property.MessageExpiryInterval -> MqttV5PropertyMessageExpiryIntervalCodec.encode(buffer, value, context)
      is MqttV5Property.ContentType -> MqttV5PropertyContentTypeCodec.encode(buffer, value, context)
      is MqttV5Property.ResponseTopic -> MqttV5PropertyResponseTopicCodec.encode(buffer, value, context)
      is MqttV5Property.CorrelationData -> MqttV5PropertyCorrelationDataCodec.encode(buffer, value, context)
      is MqttV5Property.SubscriptionIdentifier -> MqttV5PropertySubscriptionIdentifierCodec.encode(buffer, value, context)
      is MqttV5Property.SessionExpiryInterval -> MqttV5PropertySessionExpiryIntervalCodec.encode(buffer, value, context)
      is MqttV5Property.AssignedClientIdentifier -> MqttV5PropertyAssignedClientIdentifierCodec.encode(buffer, value, context)
      is MqttV5Property.ServerKeepAlive -> MqttV5PropertyServerKeepAliveCodec.encode(buffer, value, context)
      is MqttV5Property.AuthenticationMethod -> MqttV5PropertyAuthenticationMethodCodec.encode(buffer, value, context)
      is MqttV5Property.AuthenticationData -> MqttV5PropertyAuthenticationDataCodec.encode(buffer, value, context)
      is MqttV5Property.RequestProblemInformation -> MqttV5PropertyRequestProblemInformationCodec.encode(buffer, value, context)
      is MqttV5Property.WillDelayInterval -> MqttV5PropertyWillDelayIntervalCodec.encode(buffer, value, context)
      is MqttV5Property.RequestResponseInformation -> MqttV5PropertyRequestResponseInformationCodec.encode(buffer, value, context)
      is MqttV5Property.ResponseInformation -> MqttV5PropertyResponseInformationCodec.encode(buffer, value, context)
      is MqttV5Property.ServerReference -> MqttV5PropertyServerReferenceCodec.encode(buffer, value, context)
      is MqttV5Property.ReasonString -> MqttV5PropertyReasonStringCodec.encode(buffer, value, context)
      is MqttV5Property.ReceiveMaximum -> MqttV5PropertyReceiveMaximumCodec.encode(buffer, value, context)
      is MqttV5Property.TopicAliasMaximum -> MqttV5PropertyTopicAliasMaximumCodec.encode(buffer, value, context)
      is MqttV5Property.TopicAlias -> MqttV5PropertyTopicAliasCodec.encode(buffer, value, context)
      is MqttV5Property.MaximumQoS -> MqttV5PropertyMaximumQoSCodec.encode(buffer, value, context)
      is MqttV5Property.RetainAvailable -> MqttV5PropertyRetainAvailableCodec.encode(buffer, value, context)
      is MqttV5Property.UserProperty -> MqttV5PropertyUserPropertyCodec.encode(buffer, value, context)
      is MqttV5Property.MaximumPacketSize -> MqttV5PropertyMaximumPacketSizeCodec.encode(buffer, value, context)
      is MqttV5Property.WildcardSubscriptionAvailable -> MqttV5PropertyWildcardSubscriptionAvailableCodec.encode(buffer, value, context)
      is MqttV5Property.SubscriptionIdentifiersAvailable -> MqttV5PropertySubscriptionIdentifiersAvailableCodec.encode(buffer, value, context)
      is MqttV5Property.SharedSubscriptionAvailable -> MqttV5PropertySharedSubscriptionAvailableCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: MqttV5Property, context: EncodeContext): Int = when (value) {
    is MqttV5Property.PayloadFormatIndicator -> MqttV5PropertyPayloadFormatIndicatorCodec.sizeHint(value, context)
    is MqttV5Property.MessageExpiryInterval -> MqttV5PropertyMessageExpiryIntervalCodec.sizeHint(value, context)
    is MqttV5Property.ContentType -> MqttV5PropertyContentTypeCodec.sizeHint(value, context)
    is MqttV5Property.ResponseTopic -> MqttV5PropertyResponseTopicCodec.sizeHint(value, context)
    is MqttV5Property.CorrelationData -> MqttV5PropertyCorrelationDataCodec.sizeHint(value, context)
    is MqttV5Property.SubscriptionIdentifier -> MqttV5PropertySubscriptionIdentifierCodec.sizeHint(value, context)
    is MqttV5Property.SessionExpiryInterval -> MqttV5PropertySessionExpiryIntervalCodec.sizeHint(value, context)
    is MqttV5Property.AssignedClientIdentifier -> MqttV5PropertyAssignedClientIdentifierCodec.sizeHint(value, context)
    is MqttV5Property.ServerKeepAlive -> MqttV5PropertyServerKeepAliveCodec.sizeHint(value, context)
    is MqttV5Property.AuthenticationMethod -> MqttV5PropertyAuthenticationMethodCodec.sizeHint(value, context)
    is MqttV5Property.AuthenticationData -> MqttV5PropertyAuthenticationDataCodec.sizeHint(value, context)
    is MqttV5Property.RequestProblemInformation -> MqttV5PropertyRequestProblemInformationCodec.sizeHint(value, context)
    is MqttV5Property.WillDelayInterval -> MqttV5PropertyWillDelayIntervalCodec.sizeHint(value, context)
    is MqttV5Property.RequestResponseInformation -> MqttV5PropertyRequestResponseInformationCodec.sizeHint(value, context)
    is MqttV5Property.ResponseInformation -> MqttV5PropertyResponseInformationCodec.sizeHint(value, context)
    is MqttV5Property.ServerReference -> MqttV5PropertyServerReferenceCodec.sizeHint(value, context)
    is MqttV5Property.ReasonString -> MqttV5PropertyReasonStringCodec.sizeHint(value, context)
    is MqttV5Property.ReceiveMaximum -> MqttV5PropertyReceiveMaximumCodec.sizeHint(value, context)
    is MqttV5Property.TopicAliasMaximum -> MqttV5PropertyTopicAliasMaximumCodec.sizeHint(value, context)
    is MqttV5Property.TopicAlias -> MqttV5PropertyTopicAliasCodec.sizeHint(value, context)
    is MqttV5Property.MaximumQoS -> MqttV5PropertyMaximumQoSCodec.sizeHint(value, context)
    is MqttV5Property.RetainAvailable -> MqttV5PropertyRetainAvailableCodec.sizeHint(value, context)
    is MqttV5Property.UserProperty -> MqttV5PropertyUserPropertyCodec.sizeHint(value, context)
    is MqttV5Property.MaximumPacketSize -> MqttV5PropertyMaximumPacketSizeCodec.sizeHint(value, context)
    is MqttV5Property.WildcardSubscriptionAvailable -> MqttV5PropertyWildcardSubscriptionAvailableCodec.sizeHint(value, context)
    is MqttV5Property.SubscriptionIdentifiersAvailable -> MqttV5PropertySubscriptionIdentifiersAvailableCodec.sizeHint(value, context)
    is MqttV5Property.SharedSubscriptionAvailable -> MqttV5PropertySharedSubscriptionAvailableCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = MqttV5PropertyId(__discRaw)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      1 -> MqttV5PropertyPayloadFormatIndicatorCodec.frameSize(stream, baseOffset)
      2 -> MqttV5PropertyMessageExpiryIntervalCodec.frameSize(stream, baseOffset)
      3 -> MqttV5PropertyContentTypeCodec.frameSize(stream, baseOffset)
      8 -> MqttV5PropertyResponseTopicCodec.frameSize(stream, baseOffset)
      9 -> MqttV5PropertyCorrelationDataCodec.frameSize(stream, baseOffset)
      11 -> FrameSize.Unframed
      17 -> MqttV5PropertySessionExpiryIntervalCodec.frameSize(stream, baseOffset)
      18 -> MqttV5PropertyAssignedClientIdentifierCodec.frameSize(stream, baseOffset)
      19 -> MqttV5PropertyServerKeepAliveCodec.frameSize(stream, baseOffset)
      21 -> MqttV5PropertyAuthenticationMethodCodec.frameSize(stream, baseOffset)
      22 -> MqttV5PropertyAuthenticationDataCodec.frameSize(stream, baseOffset)
      23 -> MqttV5PropertyRequestProblemInformationCodec.frameSize(stream, baseOffset)
      24 -> MqttV5PropertyWillDelayIntervalCodec.frameSize(stream, baseOffset)
      25 -> MqttV5PropertyRequestResponseInformationCodec.frameSize(stream, baseOffset)
      26 -> MqttV5PropertyResponseInformationCodec.frameSize(stream, baseOffset)
      28 -> MqttV5PropertyServerReferenceCodec.frameSize(stream, baseOffset)
      31 -> MqttV5PropertyReasonStringCodec.frameSize(stream, baseOffset)
      33 -> MqttV5PropertyReceiveMaximumCodec.frameSize(stream, baseOffset)
      34 -> MqttV5PropertyTopicAliasMaximumCodec.frameSize(stream, baseOffset)
      35 -> MqttV5PropertyTopicAliasCodec.frameSize(stream, baseOffset)
      36 -> MqttV5PropertyMaximumQoSCodec.frameSize(stream, baseOffset)
      37 -> MqttV5PropertyRetainAvailableCodec.frameSize(stream, baseOffset)
      38 -> MqttV5PropertyUserPropertyCodec.frameSize(stream, baseOffset)
      39 -> MqttV5PropertyMaximumPacketSizeCodec.frameSize(stream, baseOffset)
      40 -> MqttV5PropertyWildcardSubscriptionAvailableCodec.frameSize(stream, baseOffset)
      41 -> MqttV5PropertySubscriptionIdentifiersAvailableCodec.frameSize(stream, baseOffset)
      42 -> MqttV5PropertySharedSubscriptionAvailableCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "MqttV5Property.discriminator", bufferPosition = baseOffset, expected = "one of {1, 2, 3, 8, 9, 11, 17, 18, 19, 21, 22, 23, 24, 25, 26, 28, 31, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42}", actual = """${__dispatchValue}""")
      }
    }
  }
}
