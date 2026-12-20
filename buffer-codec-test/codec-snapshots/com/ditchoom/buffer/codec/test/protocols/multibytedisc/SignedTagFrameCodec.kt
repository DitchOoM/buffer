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

public object SignedTagFrameCodec : BoundedCodec<SignedTagFrame>, FrameDetector {
  override val wireSize: WireSize =
      SignedTagFrameAlphaCodec.wireSize.or(SignedTagFrameBetaCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: SignedTagFrame, context: EncodeContext): WireSize = when (value) {
    is SignedTagFrame.Alpha -> SignedTagFrameAlphaCodec.wireSize(value, context)
    is SignedTagFrame.Beta -> SignedTagFrameBetaCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> -1
    1 -> 7
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    -1, 7 -> true
    else -> false
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): SignedTagFrame {
    val discriminatorPosition = buffer.position()
    val __discriminator = SignedTagCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.tag
    return when (__dispatchValue) {
      -1 -> SignedTagFrameAlphaCodec.decode(buffer, context)
      7 -> SignedTagFrameBetaCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "SignedTagFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {-1, 7}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SignedTagFrame,
    context: EncodeContext,
  ) {
    when (value) {
      is SignedTagFrame.Alpha -> SignedTagFrameAlphaCodec.encode(buffer, value, context)
      is SignedTagFrame.Beta -> SignedTagFrameBetaCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: SignedTagFrame, context: EncodeContext): Int = when (value) {
    is SignedTagFrame.Alpha -> SignedTagFrameAlphaCodec.sizeHint(value, context)
    is SignedTagFrame.Beta -> SignedTagFrameBetaCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 4) return FrameSize.NeedsMoreData
    val __discRawB0 = stream.peekByte(baseOffset + 0).toInt() and 0xFF
    val __discRawB1 = stream.peekByte(baseOffset + 0 + 1).toInt() and 0xFF
    val __discRawB2 = stream.peekByte(baseOffset + 0 + 2).toInt() and 0xFF
    val __discRawB3 = stream.peekByte(baseOffset + 0 + 3).toInt() and 0xFF
    val __discRaw = (__discRawB0 or (__discRawB1 shl 8) or (__discRawB2 shl 16) or (__discRawB3 shl 24))
    val __discriminator = SignedTag(__discRaw)
    val __dispatchValue = __discriminator.tag
    return when (__dispatchValue) {
      -1 -> SignedTagFrameAlphaCodec.frameSize(stream, baseOffset)
      7 -> SignedTagFrameBetaCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "SignedTagFrame.discriminator", bufferPosition = baseOffset, expected = "one of {-1, 7}", actual = """${__dispatchValue}""")
      }
    }
  }
}
