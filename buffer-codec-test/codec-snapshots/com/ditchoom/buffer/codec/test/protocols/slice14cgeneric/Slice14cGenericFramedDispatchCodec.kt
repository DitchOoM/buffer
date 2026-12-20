package com.ditchoom.buffer.codec.test.protocols.slice14cgeneric

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.test.protocols.slice14c.Slice14cTinyHeader
import com.ditchoom.buffer.codec.test.protocols.slice14c.Slice14cTinyHeaderCodec
import com.ditchoom.buffer.stream.StreamProcessor
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public class Slice14cGenericFramedDispatchCodec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : FrameDetector {
  private val withPayloadCodec: Slice14cGenericFramedDispatchWithPayloadCodec<P> =
      Slice14cGenericFramedDispatchWithPayloadCodec(payloadCodec)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 1
    1 -> 2
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    1, 2 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = Slice14cTinyHeader((firstByte and 0xFF).toUByte()).packetType

  public fun decode(buffer: ReadBuffer, context: DecodeContext): Slice14cGenericFramedDispatch<P> {
    val discriminatorPosition = buffer.position()
    val __discriminator = Slice14cTinyHeaderCodec.decode(buffer, context)
    val __dispatchValue = __discriminator.packetType
    return when (__dispatchValue) {
      1 -> Slice14cGenericFramedDispatchHeaderedCodec.decodeAfterHeader(buffer, __discriminator, context)
      2 -> withPayloadCodec.decodeAfterHeader(buffer, __discriminator, context)
      else -> {
        buffer.position(discriminatorPosition)
        throw DecodeException(fieldPath = "Slice14cGenericFramedDispatch.discriminator", bufferPosition = discriminatorPosition, expected = "one of {1, 2}", actual = """${__dispatchValue}""")
      }
    }
  }

  public fun encode(
    `value`: Slice14cGenericFramedDispatch<P>,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer {
    @Suppress("UNCHECKED_CAST")
    return when (value) {
      is Slice14cGenericFramedDispatch.Headered -> Slice14cGenericFramedDispatchHeaderedCodec.encode(value, context, factory)
      is Slice14cGenericFramedDispatch.WithPayload<*> -> withPayloadCodec.encode(value as Slice14cGenericFramedDispatch.WithPayload<P>, context, factory)
    }
  }

  /**
   * Writes [value]'s frame at [buffer]'s position, in place, through its variant's `encodeInto`.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: Slice14cGenericFramedDispatch<P>,
    context: EncodeContext,
  ) {
    @Suppress("UNCHECKED_CAST")
    when (value) {
      is Slice14cGenericFramedDispatch.Headered -> Slice14cGenericFramedDispatchHeaderedCodec.encodeInto(buffer, value, context)
      is Slice14cGenericFramedDispatch.WithPayload<*> -> withPayloadCodec.encodeInto(buffer, value as Slice14cGenericFramedDispatch.WithPayload<P>, context)
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = Companion.frameSize(stream, baseOffset)

  public companion object : FrameDetector {
    public fun <P : Payload> decodeAggregating(
      buffer: ReadBuffer,
      context: DecodeContext,
      onWithPayload: (Slice14cGenericFramedDispatchWithPayloadCodec.Partial<P>) -> Slice14cGenericFramedDispatch.WithPayload<P> = { _ -> throw DecodeException(fieldPath = "Slice14cGenericFramedDispatch.WithPayload.handler", bufferPosition = -1, expected = "consumer-supplied WithPayload handler", actual = "no handler supplied") },
    ): Slice14cGenericFramedDispatch<P> {
      val discriminatorPosition = buffer.position()
      val __discriminator = Slice14cTinyHeaderCodec.decode(buffer, context)
      buffer.position(discriminatorPosition)
      val __dispatchValue = __discriminator.packetType
      return when (__dispatchValue) {
        1 -> Slice14cGenericFramedDispatchHeaderedCodec.decode(buffer, context)
        2 -> onWithPayload(Slice14cGenericFramedDispatchWithPayloadCodec.partial<P>(buffer, context))
        else -> {
          throw DecodeException(fieldPath = "Slice14cGenericFramedDispatch.discriminator", bufferPosition = discriminatorPosition, expected = "one of {1, 2}", actual = """${__dispatchValue}""")
        }
      }
    }

    override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
  }
}
