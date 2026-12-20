package com.ditchoom.buffer.codec.test.protocols.quic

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

public object QuicPacketHeaderCodec : BoundedCodec<QuicPacketHeader>, FrameDetector {
  override val wireSize: WireSize =
      QuicPacketHeaderShortHeaderCodec.wireSize.or(QuicPacketHeaderLongHeaderCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: QuicPacketHeader, context: EncodeContext): WireSize = when (value) {
    is QuicPacketHeader.ShortHeader -> QuicPacketHeaderShortHeaderCodec.wireSize(value, context)
    is QuicPacketHeader.LongHeader -> QuicPacketHeaderLongHeaderCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 1
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 1 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = if (QuicHeaderByte((firstByte and 0xFF).toUByte()).isLongHeader) 1 else 0

  override fun decode(buffer: ReadBuffer, context: DecodeContext): QuicPacketHeader {
    val discriminatorPosition = buffer.position()
    val __discriminator = QuicHeaderByteCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = if (__discriminator.isLongHeader) 1 else 0
    return when (__dispatchValue) {
      0 -> QuicPacketHeaderShortHeaderCodec.decode(buffer, context)
      1 -> QuicPacketHeaderLongHeaderCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "QuicPacketHeader.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 1}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: QuicPacketHeader,
    context: EncodeContext,
  ) {
    when (value) {
      is QuicPacketHeader.ShortHeader -> QuicPacketHeaderShortHeaderCodec.encode(buffer, value, context)
      is QuicPacketHeader.LongHeader -> QuicPacketHeaderLongHeaderCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: QuicPacketHeader, context: EncodeContext): Int = when (value) {
    is QuicPacketHeader.ShortHeader -> QuicPacketHeaderShortHeaderCodec.sizeHint(value, context)
    is QuicPacketHeader.LongHeader -> QuicPacketHeaderLongHeaderCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val __discRaw = stream.peekByte(baseOffset + 0).toUByte()
    val __discriminator = QuicHeaderByte(__discRaw)
    val __dispatchValue = if (__discriminator.isLongHeader) 1 else 0
    return when (__dispatchValue) {
      0 -> QuicPacketHeaderShortHeaderCodec.frameSize(stream, baseOffset)
      1 -> QuicPacketHeaderLongHeaderCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "QuicPacketHeader.discriminator", bufferPosition = baseOffset, expected = "one of {0, 1}", actual = """${__dispatchValue}""")
      }
    }
  }
}
