package com.ditchoom.buffer.codec.test.protocols.mqttv5.authrc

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

public object V5AuthReasonCodeCodec : BoundedCodec<V5AuthReasonCode>, FrameDetector {
  override val wireSize: WireSize =
      V5AuthReasonCodeSuccessCodec.wireSize.or(V5AuthReasonCodeContinueAuthenticationCodec.wireSize).or(V5AuthReasonCodeReAuthenticateCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 3

  override fun wireSize(`value`: V5AuthReasonCode, context: EncodeContext): WireSize = when (value) {
    is V5AuthReasonCode.Success -> V5AuthReasonCodeSuccessCodec.wireSize(value, context)
    is V5AuthReasonCode.ContinueAuthentication -> V5AuthReasonCodeContinueAuthenticationCodec.wireSize(value, context)
    is V5AuthReasonCode.ReAuthenticate -> V5AuthReasonCodeReAuthenticateCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 24
    2 -> 25
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 24, 25 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = V5AuthReasonCodeRaw((firstByte and 0xFF).toUByte()).id

  override fun decode(buffer: ReadBuffer, context: DecodeContext): V5AuthReasonCode {
    val discriminatorPosition = buffer.position()
    val __discriminator = V5AuthReasonCodeRawCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5AuthReasonCodeSuccessCodec.decode(buffer, context)
      24 -> V5AuthReasonCodeContinueAuthenticationCodec.decode(buffer, context)
      25 -> V5AuthReasonCodeReAuthenticateCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "V5AuthReasonCode.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 24, 25}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: V5AuthReasonCode,
    context: EncodeContext,
  ) {
    when (value) {
      is V5AuthReasonCode.Success -> V5AuthReasonCodeSuccessCodec.encode(buffer, value, context)
      is V5AuthReasonCode.ContinueAuthentication -> V5AuthReasonCodeContinueAuthenticationCodec.encode(buffer, value, context)
      is V5AuthReasonCode.ReAuthenticate -> V5AuthReasonCodeReAuthenticateCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: V5AuthReasonCode, context: EncodeContext): Int = when (value) {
    is V5AuthReasonCode.Success -> V5AuthReasonCodeSuccessCodec.sizeHint(value, context)
    is V5AuthReasonCode.ContinueAuthentication -> V5AuthReasonCodeContinueAuthenticationCodec.sizeHint(value, context)
    is V5AuthReasonCode.ReAuthenticate -> V5AuthReasonCodeReAuthenticateCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = V5AuthReasonCodeRaw(__discRaw)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> V5AuthReasonCodeSuccessCodec.frameSize(stream, baseOffset)
      24 -> V5AuthReasonCodeContinueAuthenticationCodec.frameSize(stream, baseOffset)
      25 -> V5AuthReasonCodeReAuthenticateCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "V5AuthReasonCode.discriminator", bufferPosition = baseOffset, expected = "one of {0, 24, 25}", actual = """${__dispatchValue}""")
      }
    }
  }
}
