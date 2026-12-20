package com.ditchoom.buffer.codec.test.protocols.usecodecscalar

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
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

public object DispatchVarintUnionCodec : Codec<DispatchVarintUnion>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + DispatchVarintUnionSingleCodec.wireSize.or(DispatchVarintUnionMixedCodec.wireSize).or(DispatchVarintUnionMarkerCodec.wireSize).or(DispatchVarintUnionPlainCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 4

  override fun wireSize(`value`: DispatchVarintUnion, context: EncodeContext): WireSize = when (value) {
    is DispatchVarintUnion.Single -> WireSize.exact(1.bytes) + DispatchVarintUnionSingleCodec.wireSize(value, context)
    is DispatchVarintUnion.Mixed -> WireSize.exact(1.bytes) + DispatchVarintUnionMixedCodec.wireSize(value, context)
    is DispatchVarintUnion.Marker -> WireSize.exact(1.bytes) + DispatchVarintUnionMarkerCodec.wireSize(value, context)
    is DispatchVarintUnion.Plain -> WireSize.exact(1.bytes) + DispatchVarintUnionPlainCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 1
    1 -> 2
    2 -> 3
    3 -> 4
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0x01, 0x02, 0x03, 0x04 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = firstByte and 0xFF

  override fun decode(buffer: ReadBuffer, context: DecodeContext): DispatchVarintUnion {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x01 -> DispatchVarintUnionSingleCodec.decode(buffer, context)
      0x02 -> DispatchVarintUnionMixedCodec.decode(buffer, context)
      0x03 -> DispatchVarintUnionMarkerCodec.decode(buffer, context)
      0x04 -> DispatchVarintUnionPlainCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "DispatchVarintUnion.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x01, 0x02, 0x03, 0x04}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: DispatchVarintUnion,
    context: EncodeContext,
  ) {
    when (value) {
      is DispatchVarintUnion.Single -> {
        buffer.writeUByte(0x01.toUByte())
        DispatchVarintUnionSingleCodec.encode(buffer, value, context)
      }
      is DispatchVarintUnion.Mixed -> {
        buffer.writeUByte(0x02.toUByte())
        DispatchVarintUnionMixedCodec.encode(buffer, value, context)
      }
      is DispatchVarintUnion.Marker -> {
        buffer.writeUByte(0x03.toUByte())
        DispatchVarintUnionMarkerCodec.encode(buffer, value, context)
      }
      is DispatchVarintUnion.Plain -> {
        buffer.writeUByte(0x04.toUByte())
        DispatchVarintUnionPlainCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: DispatchVarintUnion, context: EncodeContext): Int = 1 + when (value) {
    is DispatchVarintUnion.Single -> DispatchVarintUnionSingleCodec.sizeHint(value, context)
    is DispatchVarintUnion.Mixed -> DispatchVarintUnionMixedCodec.sizeHint(value, context)
    is DispatchVarintUnion.Marker -> DispatchVarintUnionMarkerCodec.sizeHint(value, context)
    is DispatchVarintUnion.Plain -> DispatchVarintUnionPlainCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x01 -> DispatchVarintUnionSingleCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x02 -> DispatchVarintUnionMixedCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x03 -> DispatchVarintUnionMarkerCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x04 -> FrameSize.Unframed
      else -> {
        throw DecodeException(fieldPath = "DispatchVarintUnion.discriminator", bufferPosition = baseOffset, expected = "one of {0x01, 0x02, 0x03, 0x04}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
