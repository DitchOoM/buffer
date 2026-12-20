package com.ditchoom.buffer.codec.test.protocols.multibytedisc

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

public object UnsignedMagicFrameCodec : BoundedCodec<UnsignedMagicFrame>, FrameDetector {
  override val wireSize: WireSize =
      UnsignedMagicFrameFirstCodec.wireSize.or(UnsignedMagicFrameSecondCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: UnsignedMagicFrame, context: EncodeContext): WireSize = when (value) {
    is UnsignedMagicFrame.First -> UnsignedMagicFrameFirstCodec.wireSize(value, context)
    is UnsignedMagicFrame.Second -> UnsignedMagicFrameSecondCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 17
    1 -> 34
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    17, 34 -> true
    else -> false
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): UnsignedMagicFrame {
    val discriminatorPosition = buffer.position()
    val __discriminator = UnsignedMagicCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.tag
    return when (__dispatchValue) {
      17 -> UnsignedMagicFrameFirstCodec.decode(buffer, context)
      34 -> UnsignedMagicFrameSecondCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "UnsignedMagicFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {17, 34}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: UnsignedMagicFrame,
    context: EncodeContext,
  ) {
    when (value) {
      is UnsignedMagicFrame.First -> UnsignedMagicFrameFirstCodec.encode(buffer, value, context)
      is UnsignedMagicFrame.Second -> UnsignedMagicFrameSecondCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: UnsignedMagicFrame, context: EncodeContext): Int = when (value) {
    is UnsignedMagicFrame.First -> UnsignedMagicFrameFirstCodec.sizeHint(value, context)
    is UnsignedMagicFrame.Second -> UnsignedMagicFrameSecondCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 8) return FrameSize.NeedsMoreData
    val __discRawB0 = stream.peekByte(baseOffset + 0).toLong() and 0xFFL
    val __discRawB1 = stream.peekByte(baseOffset + 0 + 1).toLong() and 0xFFL
    val __discRawB2 = stream.peekByte(baseOffset + 0 + 2).toLong() and 0xFFL
    val __discRawB3 = stream.peekByte(baseOffset + 0 + 3).toLong() and 0xFFL
    val __discRawB4 = stream.peekByte(baseOffset + 0 + 4).toLong() and 0xFFL
    val __discRawB5 = stream.peekByte(baseOffset + 0 + 5).toLong() and 0xFFL
    val __discRawB6 = stream.peekByte(baseOffset + 0 + 6).toLong() and 0xFFL
    val __discRawB7 = stream.peekByte(baseOffset + 0 + 7).toLong() and 0xFFL
    val __discRaw = (__discRawB0 or (__discRawB1 shl 8) or (__discRawB2 shl 16) or (__discRawB3 shl 24) or (__discRawB4 shl 32) or (__discRawB5 shl 40) or (__discRawB6 shl 48) or (__discRawB7 shl 56)).toULong()
    val __discriminator = UnsignedMagic(__discRaw)
    val __dispatchValue = __discriminator.tag
    return when (__dispatchValue) {
      17 -> UnsignedMagicFrameFirstCodec.frameSize(stream, baseOffset)
      34 -> UnsignedMagicFrameSecondCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "UnsignedMagicFrame.discriminator", bufferPosition = baseOffset, expected = "one of {17, 34}", actual = """${__dispatchValue}""")
      }
    }
  }
}
