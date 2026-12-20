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

public object SignedSelectorFrameCodec : BoundedCodec<SignedSelectorFrame>, FrameDetector {
  override val wireSize: WireSize =
      SignedSelectorFrameTwoCodec.wireSize.or(SignedSelectorFrameNineCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: SignedSelectorFrame, context: EncodeContext): WireSize = when (value) {
    is SignedSelectorFrame.Two -> SignedSelectorFrameTwoCodec.wireSize(value, context)
    is SignedSelectorFrame.Nine -> SignedSelectorFrameNineCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 2
    1 -> 9
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    2, 9 -> true
    else -> false
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): SignedSelectorFrame {
    val discriminatorPosition = buffer.position()
    val __discriminator = SignedSelectorCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.kind
    return when (__dispatchValue) {
      2 -> SignedSelectorFrameTwoCodec.decode(buffer, context)
      9 -> SignedSelectorFrameNineCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "SignedSelectorFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {2, 9}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SignedSelectorFrame,
    context: EncodeContext,
  ) {
    when (value) {
      is SignedSelectorFrame.Two -> SignedSelectorFrameTwoCodec.encode(buffer, value, context)
      is SignedSelectorFrame.Nine -> SignedSelectorFrameNineCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: SignedSelectorFrame, context: EncodeContext): Int = when (value) {
    is SignedSelectorFrame.Two -> SignedSelectorFrameTwoCodec.sizeHint(value, context)
    is SignedSelectorFrame.Nine -> SignedSelectorFrameNineCodec.sizeHint(value, context)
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
    val __discRaw = ((__discRawB0 shl 56) or (__discRawB1 shl 48) or (__discRawB2 shl 40) or (__discRawB3 shl 32) or (__discRawB4 shl 24) or (__discRawB5 shl 16) or (__discRawB6 shl 8) or __discRawB7)
    val __discriminator = SignedSelector(__discRaw)
    val __dispatchValue = __discriminator.kind
    return when (__dispatchValue) {
      2 -> SignedSelectorFrameTwoCodec.frameSize(stream, baseOffset)
      9 -> SignedSelectorFrameNineCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "SignedSelectorFrame.discriminator", bufferPosition = baseOffset, expected = "one of {2, 9}", actual = """${__dispatchValue}""")
      }
    }
  }
}
