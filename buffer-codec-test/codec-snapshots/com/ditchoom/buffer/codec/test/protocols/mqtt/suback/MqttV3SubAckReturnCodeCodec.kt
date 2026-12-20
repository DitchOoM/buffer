package com.ditchoom.buffer.codec.test.protocols.mqtt.suback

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

public object MqttV3SubAckReturnCodeCodec : BoundedCodec<MqttV3SubAckReturnCode>, FrameDetector {
  override val wireSize: WireSize =
      MqttV3SubAckReturnCodeSuccessMaximumQoS0Codec.wireSize.or(MqttV3SubAckReturnCodeSuccessMaximumQoS1Codec.wireSize).or(MqttV3SubAckReturnCodeSuccessMaximumQoS2Codec.wireSize).or(MqttV3SubAckReturnCodeFailureCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 4

  override fun wireSize(`value`: MqttV3SubAckReturnCode, context: EncodeContext): WireSize = when (value) {
    is MqttV3SubAckReturnCode.SuccessMaximumQoS0 -> MqttV3SubAckReturnCodeSuccessMaximumQoS0Codec.wireSize(value, context)
    is MqttV3SubAckReturnCode.SuccessMaximumQoS1 -> MqttV3SubAckReturnCodeSuccessMaximumQoS1Codec.wireSize(value, context)
    is MqttV3SubAckReturnCode.SuccessMaximumQoS2 -> MqttV3SubAckReturnCodeSuccessMaximumQoS2Codec.wireSize(value, context)
    is MqttV3SubAckReturnCode.Failure -> MqttV3SubAckReturnCodeFailureCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 1
    2 -> 2
    3 -> 128
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 1, 2, 128 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = MqttV3SubAckReturnCodeRaw((firstByte and 0xFF).toUByte()).id

  override fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV3SubAckReturnCode {
    val discriminatorPosition = buffer.position()
    val __discriminator = MqttV3SubAckReturnCodeRawCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> MqttV3SubAckReturnCodeSuccessMaximumQoS0Codec.decode(buffer, context)
      1 -> MqttV3SubAckReturnCodeSuccessMaximumQoS1Codec.decode(buffer, context)
      2 -> MqttV3SubAckReturnCodeSuccessMaximumQoS2Codec.decode(buffer, context)
      128 -> MqttV3SubAckReturnCodeFailureCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "MqttV3SubAckReturnCode.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 1, 2, 128}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: MqttV3SubAckReturnCode,
    context: EncodeContext,
  ) {
    when (value) {
      is MqttV3SubAckReturnCode.SuccessMaximumQoS0 -> MqttV3SubAckReturnCodeSuccessMaximumQoS0Codec.encode(buffer, value, context)
      is MqttV3SubAckReturnCode.SuccessMaximumQoS1 -> MqttV3SubAckReturnCodeSuccessMaximumQoS1Codec.encode(buffer, value, context)
      is MqttV3SubAckReturnCode.SuccessMaximumQoS2 -> MqttV3SubAckReturnCodeSuccessMaximumQoS2Codec.encode(buffer, value, context)
      is MqttV3SubAckReturnCode.Failure -> MqttV3SubAckReturnCodeFailureCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: MqttV3SubAckReturnCode, context: EncodeContext): Int = when (value) {
    is MqttV3SubAckReturnCode.SuccessMaximumQoS0 -> MqttV3SubAckReturnCodeSuccessMaximumQoS0Codec.sizeHint(value, context)
    is MqttV3SubAckReturnCode.SuccessMaximumQoS1 -> MqttV3SubAckReturnCodeSuccessMaximumQoS1Codec.sizeHint(value, context)
    is MqttV3SubAckReturnCode.SuccessMaximumQoS2 -> MqttV3SubAckReturnCodeSuccessMaximumQoS2Codec.sizeHint(value, context)
    is MqttV3SubAckReturnCode.Failure -> MqttV3SubAckReturnCodeFailureCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = MqttV3SubAckReturnCodeRaw(__discRaw)
    val __dispatchValue = __discriminator.id
    return when (__dispatchValue) {
      0 -> MqttV3SubAckReturnCodeSuccessMaximumQoS0Codec.frameSize(stream, baseOffset)
      1 -> MqttV3SubAckReturnCodeSuccessMaximumQoS1Codec.frameSize(stream, baseOffset)
      2 -> MqttV3SubAckReturnCodeSuccessMaximumQoS2Codec.frameSize(stream, baseOffset)
      128 -> MqttV3SubAckReturnCodeFailureCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "MqttV3SubAckReturnCode.discriminator", bufferPosition = baseOffset, expected = "one of {0, 1, 2, 128}", actual = """${__dispatchValue}""")
      }
    }
  }
}
