package com.ditchoom.buffer.codec.test.protocols.tcp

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

public object TcpSegmentByFlagsCodec : BoundedCodec<TcpSegmentByFlags>, FrameDetector {
  override val wireSize: WireSize =
      TcpSegmentByFlagsSynCodec.wireSize.or(TcpSegmentByFlagsRstCodec.wireSize).or(TcpSegmentByFlagsAckCodec.wireSize).or(TcpSegmentByFlagsFinAckCodec.wireSize).or(TcpSegmentByFlagsSynAckCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 5

  override fun wireSize(`value`: TcpSegmentByFlags, context: EncodeContext): WireSize = when (value) {
    is TcpSegmentByFlags.Syn -> TcpSegmentByFlagsSynCodec.wireSize(value, context)
    is TcpSegmentByFlags.Rst -> TcpSegmentByFlagsRstCodec.wireSize(value, context)
    is TcpSegmentByFlags.Ack -> TcpSegmentByFlagsAckCodec.wireSize(value, context)
    is TcpSegmentByFlags.FinAck -> TcpSegmentByFlagsFinAckCodec.wireSize(value, context)
    is TcpSegmentByFlags.SynAck -> TcpSegmentByFlagsSynAckCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 2
    1 -> 4
    2 -> 16
    3 -> 17
    4 -> 18
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    2, 4, 16, 17, 18 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = TcpFlagsByte((firstByte and 0xFF).toUByte()).flags.toInt()

  override fun decode(buffer: ReadBuffer, context: DecodeContext): TcpSegmentByFlags {
    val discriminatorPosition = buffer.position()
    val __discriminator = TcpFlagsByteCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.flags.toInt()
    return when (__dispatchValue) {
      2 -> TcpSegmentByFlagsSynCodec.decode(buffer, context)
      4 -> TcpSegmentByFlagsRstCodec.decode(buffer, context)
      16 -> TcpSegmentByFlagsAckCodec.decode(buffer, context)
      17 -> TcpSegmentByFlagsFinAckCodec.decode(buffer, context)
      18 -> TcpSegmentByFlagsSynAckCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "TcpSegmentByFlags.discriminator", bufferPosition = discriminatorPosition, expected = "one of {2, 4, 16, 17, 18}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: TcpSegmentByFlags,
    context: EncodeContext,
  ) {
    when (value) {
      is TcpSegmentByFlags.Syn -> TcpSegmentByFlagsSynCodec.encode(buffer, value, context)
      is TcpSegmentByFlags.Rst -> TcpSegmentByFlagsRstCodec.encode(buffer, value, context)
      is TcpSegmentByFlags.Ack -> TcpSegmentByFlagsAckCodec.encode(buffer, value, context)
      is TcpSegmentByFlags.FinAck -> TcpSegmentByFlagsFinAckCodec.encode(buffer, value, context)
      is TcpSegmentByFlags.SynAck -> TcpSegmentByFlagsSynAckCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: TcpSegmentByFlags, context: EncodeContext): Int = when (value) {
    is TcpSegmentByFlags.Syn -> TcpSegmentByFlagsSynCodec.sizeHint(value, context)
    is TcpSegmentByFlags.Rst -> TcpSegmentByFlagsRstCodec.sizeHint(value, context)
    is TcpSegmentByFlags.Ack -> TcpSegmentByFlagsAckCodec.sizeHint(value, context)
    is TcpSegmentByFlags.FinAck -> TcpSegmentByFlagsFinAckCodec.sizeHint(value, context)
    is TcpSegmentByFlags.SynAck -> TcpSegmentByFlagsSynAckCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = TcpFlagsByte(__discRaw)
    val __dispatchValue = __discriminator.flags.toInt()
    return when (__dispatchValue) {
      2 -> TcpSegmentByFlagsSynCodec.frameSize(stream, baseOffset)
      4 -> TcpSegmentByFlagsRstCodec.frameSize(stream, baseOffset)
      16 -> TcpSegmentByFlagsAckCodec.frameSize(stream, baseOffset)
      17 -> TcpSegmentByFlagsFinAckCodec.frameSize(stream, baseOffset)
      18 -> TcpSegmentByFlagsSynAckCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "TcpSegmentByFlags.discriminator", bufferPosition = baseOffset, expected = "one of {2, 4, 16, 17, 18}", actual = """${__dispatchValue}""")
      }
    }
  }
}
