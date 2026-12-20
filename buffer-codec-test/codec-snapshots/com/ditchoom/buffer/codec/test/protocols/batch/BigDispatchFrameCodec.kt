package com.ditchoom.buffer.codec.test.protocols.batch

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

public object BigDispatchFrameCodec : BoundedCodec<BigDispatchFrame>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + BigDispatchFrameTypeACodec.wireSize.or(BigDispatchFrameTypeBCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: BigDispatchFrame, context: EncodeContext): WireSize = when (value) {
    is BigDispatchFrame.TypeA -> WireSize.exact(1.bytes) + BigDispatchFrameTypeACodec.wireSize(value, context)
    is BigDispatchFrame.TypeB -> WireSize.exact(1.bytes) + BigDispatchFrameTypeBCodec.wireSize(value, context)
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

  override fun decode(buffer: ReadBuffer, context: DecodeContext): BigDispatchFrame {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x01 -> BigDispatchFrameTypeACodec.decode(buffer, context)
      0x02 -> BigDispatchFrameTypeBCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "BigDispatchFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x01, 0x02}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: BigDispatchFrame,
    context: EncodeContext,
  ) {
    when (value) {
      is BigDispatchFrame.TypeA -> {
        buffer.writeUByte(0x01.toUByte())
        BigDispatchFrameTypeACodec.encode(buffer, value, context)
      }
      is BigDispatchFrame.TypeB -> {
        buffer.writeUByte(0x02.toUByte())
        BigDispatchFrameTypeBCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: BigDispatchFrame, context: EncodeContext): Int = 1 + when (value) {
    is BigDispatchFrame.TypeA -> BigDispatchFrameTypeACodec.sizeHint(value, context)
    is BigDispatchFrame.TypeB -> BigDispatchFrameTypeBCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x01 -> BigDispatchFrameTypeACodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x02 -> BigDispatchFrameTypeBCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "BigDispatchFrame.discriminator", bufferPosition = baseOffset, expected = "one of {0x01, 0x02}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
