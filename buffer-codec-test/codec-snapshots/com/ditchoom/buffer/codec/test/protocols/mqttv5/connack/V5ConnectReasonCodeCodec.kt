package com.ditchoom.buffer.codec.test.protocols.mqttv5.connack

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

public object V5ConnectReasonCodeCodec : BoundedCodec<V5ConnectReasonCode>, FrameDetector {
  override val wireSize: WireSize =
      V5ConnectReasonCodeSuccessCodec.wireSize.or(V5ConnectReasonCodeUnspecifiedErrorCodec.wireSize).or(V5ConnectReasonCodeMalformedPacketCodec.wireSize).or(V5ConnectReasonCodeProtocolErrorCodec.wireSize).or(V5ConnectReasonCodeImplementationSpecificErrorCodec.wireSize).or(V5ConnectReasonCodeUnsupportedProtocolVersionCodec.wireSize).or(V5ConnectReasonCodeClientIdentifierNotValidCodec.wireSize).or(V5ConnectReasonCodeBadUserNameOrPasswordCodec.wireSize).or(V5ConnectReasonCodeNotAuthorizedCodec.wireSize).or(V5ConnectReasonCodeServerUnavailableCodec.wireSize).or(V5ConnectReasonCodeServerBusyCodec.wireSize).or(V5ConnectReasonCodeBannedCodec.wireSize).or(V5ConnectReasonCodeBadAuthenticationMethodCodec.wireSize).or(V5ConnectReasonCodeTopicNameInvalidCodec.wireSize).or(V5ConnectReasonCodePacketTooLargeCodec.wireSize).or(V5ConnectReasonCodeQuotaExceededCodec.wireSize).or(V5ConnectReasonCodePayloadFormatInvalidCodec.wireSize).or(V5ConnectReasonCodeRetainNotSupportedCodec.wireSize).or(V5ConnectReasonCodeQoSNotSupportedCodec.wireSize).or(V5ConnectReasonCodeUseAnotherServerCodec.wireSize).or(V5ConnectReasonCodeServerMovedCodec.wireSize).or(V5ConnectReasonCodeConnectionRateExceededCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 22

  override fun wireSize(`value`: V5ConnectReasonCode, context: EncodeContext): WireSize = when (value) {
    is V5ConnectReasonCode.Success -> V5ConnectReasonCodeSuccessCodec.wireSize(value, context)
    is V5ConnectReasonCode.UnspecifiedError -> V5ConnectReasonCodeUnspecifiedErrorCodec.wireSize(value, context)
    is V5ConnectReasonCode.MalformedPacket -> V5ConnectReasonCodeMalformedPacketCodec.wireSize(value, context)
    is V5ConnectReasonCode.ProtocolError -> V5ConnectReasonCodeProtocolErrorCodec.wireSize(value, context)
    is V5ConnectReasonCode.ImplementationSpecificError -> V5ConnectReasonCodeImplementationSpecificErrorCodec.wireSize(value, context)
    is V5ConnectReasonCode.UnsupportedProtocolVersion -> V5ConnectReasonCodeUnsupportedProtocolVersionCodec.wireSize(value, context)
    is V5ConnectReasonCode.ClientIdentifierNotValid -> V5ConnectReasonCodeClientIdentifierNotValidCodec.wireSize(value, context)
    is V5ConnectReasonCode.BadUserNameOrPassword -> V5ConnectReasonCodeBadUserNameOrPasswordCodec.wireSize(value, context)
    is V5ConnectReasonCode.NotAuthorized -> V5ConnectReasonCodeNotAuthorizedCodec.wireSize(value, context)
    is V5ConnectReasonCode.ServerUnavailable -> V5ConnectReasonCodeServerUnavailableCodec.wireSize(value, context)
    is V5ConnectReasonCode.ServerBusy -> V5ConnectReasonCodeServerBusyCodec.wireSize(value, context)
    is V5ConnectReasonCode.Banned -> V5ConnectReasonCodeBannedCodec.wireSize(value, context)
    is V5ConnectReasonCode.BadAuthenticationMethod -> V5ConnectReasonCodeBadAuthenticationMethodCodec.wireSize(value, context)
    is V5ConnectReasonCode.TopicNameInvalid -> V5ConnectReasonCodeTopicNameInvalidCodec.wireSize(value, context)
    is V5ConnectReasonCode.PacketTooLarge -> V5ConnectReasonCodePacketTooLargeCodec.wireSize(value, context)
    is V5ConnectReasonCode.QuotaExceeded -> V5ConnectReasonCodeQuotaExceededCodec.wireSize(value, context)
    is V5ConnectReasonCode.PayloadFormatInvalid -> V5ConnectReasonCodePayloadFormatInvalidCodec.wireSize(value, context)
    is V5ConnectReasonCode.RetainNotSupported -> V5ConnectReasonCodeRetainNotSupportedCodec.wireSize(value, context)
    is V5ConnectReasonCode.QoSNotSupported -> V5ConnectReasonCodeQoSNotSupportedCodec.wireSize(value, context)
    is V5ConnectReasonCode.UseAnotherServer -> V5ConnectReasonCodeUseAnotherServerCodec.wireSize(value, context)
    is V5ConnectReasonCode.ServerMoved -> V5ConnectReasonCodeServerMovedCodec.wireSize(value, context)
    is V5ConnectReasonCode.ConnectionRateExceeded -> V5ConnectReasonCodeConnectionRateExceededCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 128
    2 -> 129
    3 -> 130
    4 -> 131
    5 -> 132
    6 -> 133
    7 -> 134
    8 -> 135
    9 -> 136
    10 -> 137
    11 -> 138
    12 -> 140
    13 -> 144
    14 -> 149
    15 -> 151
    16 -> 153
    17 -> 154
    18 -> 155
    19 -> 156
    20 -> 157
    21 -> 159
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 128, 129, 130, 131, 132, 133, 134, 135, 136, 137, 138, 140, 144, 149, 151, 153, 154, 155, 156, 157, 159 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = V5ConnectReasonCodeRaw((firstByte and 0xFF).toUByte()).id

  override fun decode(buffer: ReadBuffer, context: DecodeContext): V5ConnectReasonCode {
    val discriminatorPosition = buffer.position()
    val __discriminator = V5ConnectReasonCodeRawCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5ConnectReasonCodeSuccessCodec.decode(buffer, context)
      128 -> V5ConnectReasonCodeUnspecifiedErrorCodec.decode(buffer, context)
      129 -> V5ConnectReasonCodeMalformedPacketCodec.decode(buffer, context)
      130 -> V5ConnectReasonCodeProtocolErrorCodec.decode(buffer, context)
      131 -> V5ConnectReasonCodeImplementationSpecificErrorCodec.decode(buffer, context)
      132 -> V5ConnectReasonCodeUnsupportedProtocolVersionCodec.decode(buffer, context)
      133 -> V5ConnectReasonCodeClientIdentifierNotValidCodec.decode(buffer, context)
      134 -> V5ConnectReasonCodeBadUserNameOrPasswordCodec.decode(buffer, context)
      135 -> V5ConnectReasonCodeNotAuthorizedCodec.decode(buffer, context)
      136 -> V5ConnectReasonCodeServerUnavailableCodec.decode(buffer, context)
      137 -> V5ConnectReasonCodeServerBusyCodec.decode(buffer, context)
      138 -> V5ConnectReasonCodeBannedCodec.decode(buffer, context)
      140 -> V5ConnectReasonCodeBadAuthenticationMethodCodec.decode(buffer, context)
      144 -> V5ConnectReasonCodeTopicNameInvalidCodec.decode(buffer, context)
      149 -> V5ConnectReasonCodePacketTooLargeCodec.decode(buffer, context)
      151 -> V5ConnectReasonCodeQuotaExceededCodec.decode(buffer, context)
      153 -> V5ConnectReasonCodePayloadFormatInvalidCodec.decode(buffer, context)
      154 -> V5ConnectReasonCodeRetainNotSupportedCodec.decode(buffer, context)
      155 -> V5ConnectReasonCodeQoSNotSupportedCodec.decode(buffer, context)
      156 -> V5ConnectReasonCodeUseAnotherServerCodec.decode(buffer, context)
      157 -> V5ConnectReasonCodeServerMovedCodec.decode(buffer, context)
      159 -> V5ConnectReasonCodeConnectionRateExceededCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "V5ConnectReasonCode.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 128, 129, 130, 131, 132, 133, 134, 135, 136, 137, 138, 140, 144, 149, 151, 153, 154, 155, 156, 157, 159}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: V5ConnectReasonCode,
    context: EncodeContext,
  ) {
    when (value) {
      is V5ConnectReasonCode.Success -> V5ConnectReasonCodeSuccessCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.UnspecifiedError -> V5ConnectReasonCodeUnspecifiedErrorCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.MalformedPacket -> V5ConnectReasonCodeMalformedPacketCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.ProtocolError -> V5ConnectReasonCodeProtocolErrorCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.ImplementationSpecificError -> V5ConnectReasonCodeImplementationSpecificErrorCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.UnsupportedProtocolVersion -> V5ConnectReasonCodeUnsupportedProtocolVersionCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.ClientIdentifierNotValid -> V5ConnectReasonCodeClientIdentifierNotValidCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.BadUserNameOrPassword -> V5ConnectReasonCodeBadUserNameOrPasswordCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.NotAuthorized -> V5ConnectReasonCodeNotAuthorizedCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.ServerUnavailable -> V5ConnectReasonCodeServerUnavailableCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.ServerBusy -> V5ConnectReasonCodeServerBusyCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.Banned -> V5ConnectReasonCodeBannedCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.BadAuthenticationMethod -> V5ConnectReasonCodeBadAuthenticationMethodCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.TopicNameInvalid -> V5ConnectReasonCodeTopicNameInvalidCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.PacketTooLarge -> V5ConnectReasonCodePacketTooLargeCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.QuotaExceeded -> V5ConnectReasonCodeQuotaExceededCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.PayloadFormatInvalid -> V5ConnectReasonCodePayloadFormatInvalidCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.RetainNotSupported -> V5ConnectReasonCodeRetainNotSupportedCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.QoSNotSupported -> V5ConnectReasonCodeQoSNotSupportedCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.UseAnotherServer -> V5ConnectReasonCodeUseAnotherServerCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.ServerMoved -> V5ConnectReasonCodeServerMovedCodec.encode(buffer, value, context)
      is V5ConnectReasonCode.ConnectionRateExceeded -> V5ConnectReasonCodeConnectionRateExceededCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: V5ConnectReasonCode, context: EncodeContext): Int = when (value) {
    is V5ConnectReasonCode.Success -> V5ConnectReasonCodeSuccessCodec.sizeHint(value, context)
    is V5ConnectReasonCode.UnspecifiedError -> V5ConnectReasonCodeUnspecifiedErrorCodec.sizeHint(value, context)
    is V5ConnectReasonCode.MalformedPacket -> V5ConnectReasonCodeMalformedPacketCodec.sizeHint(value, context)
    is V5ConnectReasonCode.ProtocolError -> V5ConnectReasonCodeProtocolErrorCodec.sizeHint(value, context)
    is V5ConnectReasonCode.ImplementationSpecificError -> V5ConnectReasonCodeImplementationSpecificErrorCodec.sizeHint(value, context)
    is V5ConnectReasonCode.UnsupportedProtocolVersion -> V5ConnectReasonCodeUnsupportedProtocolVersionCodec.sizeHint(value, context)
    is V5ConnectReasonCode.ClientIdentifierNotValid -> V5ConnectReasonCodeClientIdentifierNotValidCodec.sizeHint(value, context)
    is V5ConnectReasonCode.BadUserNameOrPassword -> V5ConnectReasonCodeBadUserNameOrPasswordCodec.sizeHint(value, context)
    is V5ConnectReasonCode.NotAuthorized -> V5ConnectReasonCodeNotAuthorizedCodec.sizeHint(value, context)
    is V5ConnectReasonCode.ServerUnavailable -> V5ConnectReasonCodeServerUnavailableCodec.sizeHint(value, context)
    is V5ConnectReasonCode.ServerBusy -> V5ConnectReasonCodeServerBusyCodec.sizeHint(value, context)
    is V5ConnectReasonCode.Banned -> V5ConnectReasonCodeBannedCodec.sizeHint(value, context)
    is V5ConnectReasonCode.BadAuthenticationMethod -> V5ConnectReasonCodeBadAuthenticationMethodCodec.sizeHint(value, context)
    is V5ConnectReasonCode.TopicNameInvalid -> V5ConnectReasonCodeTopicNameInvalidCodec.sizeHint(value, context)
    is V5ConnectReasonCode.PacketTooLarge -> V5ConnectReasonCodePacketTooLargeCodec.sizeHint(value, context)
    is V5ConnectReasonCode.QuotaExceeded -> V5ConnectReasonCodeQuotaExceededCodec.sizeHint(value, context)
    is V5ConnectReasonCode.PayloadFormatInvalid -> V5ConnectReasonCodePayloadFormatInvalidCodec.sizeHint(value, context)
    is V5ConnectReasonCode.RetainNotSupported -> V5ConnectReasonCodeRetainNotSupportedCodec.sizeHint(value, context)
    is V5ConnectReasonCode.QoSNotSupported -> V5ConnectReasonCodeQoSNotSupportedCodec.sizeHint(value, context)
    is V5ConnectReasonCode.UseAnotherServer -> V5ConnectReasonCodeUseAnotherServerCodec.sizeHint(value, context)
    is V5ConnectReasonCode.ServerMoved -> V5ConnectReasonCodeServerMovedCodec.sizeHint(value, context)
    is V5ConnectReasonCode.ConnectionRateExceeded -> V5ConnectReasonCodeConnectionRateExceededCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = V5ConnectReasonCodeRaw(__discRaw)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5ConnectReasonCodeSuccessCodec.frameSize(stream, baseOffset)
      128 -> V5ConnectReasonCodeUnspecifiedErrorCodec.frameSize(stream, baseOffset)
      129 -> V5ConnectReasonCodeMalformedPacketCodec.frameSize(stream, baseOffset)
      130 -> V5ConnectReasonCodeProtocolErrorCodec.frameSize(stream, baseOffset)
      131 -> V5ConnectReasonCodeImplementationSpecificErrorCodec.frameSize(stream, baseOffset)
      132 -> V5ConnectReasonCodeUnsupportedProtocolVersionCodec.frameSize(stream, baseOffset)
      133 -> V5ConnectReasonCodeClientIdentifierNotValidCodec.frameSize(stream, baseOffset)
      134 -> V5ConnectReasonCodeBadUserNameOrPasswordCodec.frameSize(stream, baseOffset)
      135 -> V5ConnectReasonCodeNotAuthorizedCodec.frameSize(stream, baseOffset)
      136 -> V5ConnectReasonCodeServerUnavailableCodec.frameSize(stream, baseOffset)
      137 -> V5ConnectReasonCodeServerBusyCodec.frameSize(stream, baseOffset)
      138 -> V5ConnectReasonCodeBannedCodec.frameSize(stream, baseOffset)
      140 -> V5ConnectReasonCodeBadAuthenticationMethodCodec.frameSize(stream, baseOffset)
      144 -> V5ConnectReasonCodeTopicNameInvalidCodec.frameSize(stream, baseOffset)
      149 -> V5ConnectReasonCodePacketTooLargeCodec.frameSize(stream, baseOffset)
      151 -> V5ConnectReasonCodeQuotaExceededCodec.frameSize(stream, baseOffset)
      153 -> V5ConnectReasonCodePayloadFormatInvalidCodec.frameSize(stream, baseOffset)
      154 -> V5ConnectReasonCodeRetainNotSupportedCodec.frameSize(stream, baseOffset)
      155 -> V5ConnectReasonCodeQoSNotSupportedCodec.frameSize(stream, baseOffset)
      156 -> V5ConnectReasonCodeUseAnotherServerCodec.frameSize(stream, baseOffset)
      157 -> V5ConnectReasonCodeServerMovedCodec.frameSize(stream, baseOffset)
      159 -> V5ConnectReasonCodeConnectionRateExceededCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "V5ConnectReasonCode.discriminator", bufferPosition = baseOffset, expected = "one of {0, 128, 129, 130, 131, 132, 133, 134, 135, 136, 137, 138, 140, 144, 149, 151, 153, 154, 155, 156, 157, 159}", actual = """${__dispatchValue}""")
      }
    }
  }
}
