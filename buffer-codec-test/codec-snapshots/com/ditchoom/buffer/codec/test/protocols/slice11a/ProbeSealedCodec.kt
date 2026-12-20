package com.ditchoom.buffer.codec.test.protocols.slice11a

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public object ProbeSealedCodec : BoundedCodec<ProbeSealed>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + ProbeSealedTag1Codec.wireSize.or(ProbeSealedTag2Codec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: ProbeSealed, context: EncodeContext): WireSize = when (value) {
    is ProbeSealed.Tag1 -> WireSize.exact(1.bytes) + ProbeSealedTag1Codec.wireSize(value, context)
    is ProbeSealed.Tag2 -> WireSize.exact(1.bytes) + ProbeSealedTag2Codec.wireSize(value, context)
  }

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
    0x01, 0x02 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = firstByte and 0xFF

  override fun decode(buffer: ReadBuffer, context: DecodeContext): ProbeSealed {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x01 -> ProbeSealedTag1Codec.decode(buffer, context)
      0x02 -> ProbeSealedTag2Codec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "ProbeSealed.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x01, 0x02}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: ProbeSealed,
    context: EncodeContext,
  ) {
    when (value) {
      is ProbeSealed.Tag1 -> {
        buffer.writeUByte(0x01.toUByte())
        ProbeSealedTag1Codec.encode(buffer, value, context)
      }
      is ProbeSealed.Tag2 -> {
        buffer.writeUByte(0x02.toUByte())
        ProbeSealedTag2Codec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: ProbeSealed, context: EncodeContext): Int = 1 + when (value) {
    is ProbeSealed.Tag1 -> ProbeSealedTag1Codec.sizeHint(value, context)
    is ProbeSealed.Tag2 -> ProbeSealedTag2Codec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x01 -> ProbeSealedTag1Codec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x02 -> ProbeSealedTag2Codec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "ProbeSealed.discriminator", bufferPosition = baseOffset, expected = "one of {0x01, 0x02}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
