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

public object SignedOpcodeFrameCodec : BoundedCodec<SignedOpcodeFrame>, FrameDetector {
  override val wireSize: WireSize =
      SignedOpcodeFrameNegativeCodec.wireSize.or(SignedOpcodeFramePositiveCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: SignedOpcodeFrame, context: EncodeContext): WireSize = when (value) {
    is SignedOpcodeFrame.Negative -> SignedOpcodeFrameNegativeCodec.wireSize(value, context)
    is SignedOpcodeFrame.Positive -> SignedOpcodeFramePositiveCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> -2
    1 -> 1
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    -2, 1 -> true
    else -> false
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): SignedOpcodeFrame {
    val discriminatorPosition = buffer.position()
    val __discriminator = SignedOpcodeCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.code
    return when (__dispatchValue) {
      -2 -> SignedOpcodeFrameNegativeCodec.decode(buffer, context)
      1 -> SignedOpcodeFramePositiveCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "SignedOpcodeFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {-2, 1}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SignedOpcodeFrame,
    context: EncodeContext,
  ) {
    when (value) {
      is SignedOpcodeFrame.Negative -> SignedOpcodeFrameNegativeCodec.encode(buffer, value, context)
      is SignedOpcodeFrame.Positive -> SignedOpcodeFramePositiveCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: SignedOpcodeFrame, context: EncodeContext): Int = when (value) {
    is SignedOpcodeFrame.Negative -> SignedOpcodeFrameNegativeCodec.sizeHint(value, context)
    is SignedOpcodeFrame.Positive -> SignedOpcodeFramePositiveCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 2) return FrameSize.NeedsMoreData
    val __discRawB0 = stream.peekByte(baseOffset + 0).toInt() and 0xFF
    val __discRawB1 = stream.peekByte(baseOffset + 0 + 1).toInt() and 0xFF
    val __discRaw = ((__discRawB0 shl 8) or __discRawB1).toShort()
    val __discriminator = SignedOpcode(__discRaw)
    val __dispatchValue = __discriminator.code
    return when (__dispatchValue) {
      -2 -> SignedOpcodeFrameNegativeCodec.frameSize(stream, baseOffset)
      1 -> SignedOpcodeFramePositiveCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "SignedOpcodeFrame.discriminator", bufferPosition = baseOffset, expected = "one of {-2, 1}", actual = """${__dispatchValue}""")
      }
    }
  }
}
