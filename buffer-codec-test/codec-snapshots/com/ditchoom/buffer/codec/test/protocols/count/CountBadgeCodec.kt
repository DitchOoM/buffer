package com.ditchoom.buffer.codec.test.protocols.count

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

public object CountBadgeCodec : BoundedCodec<CountBadge>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + CountBadgeNamedCodec.wireSize.or(CountBadgeAnonymousCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: CountBadge, context: EncodeContext): WireSize = when (value) {
    is CountBadge.Named -> WireSize.exact(1.bytes) + CountBadgeNamedCodec.wireSize(value, context)
    is CountBadge.Anonymous -> WireSize.exact(1.bytes) + CountBadgeAnonymousCodec.wireSize(value, context)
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
    0x00, 0x01 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = firstByte and 0xFF

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CountBadge {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x00 -> CountBadgeNamedCodec.decode(buffer, context)
      0x01 -> CountBadgeAnonymousCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "CountBadge.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x00, 0x01}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CountBadge,
    context: EncodeContext,
  ) {
    when (value) {
      is CountBadge.Named -> {
        buffer.writeUByte(0x00.toUByte())
        CountBadgeNamedCodec.encode(buffer, value, context)
      }
      is CountBadge.Anonymous -> {
        buffer.writeUByte(0x01.toUByte())
        CountBadgeAnonymousCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: CountBadge, context: EncodeContext): Int = 1 + when (value) {
    is CountBadge.Named -> CountBadgeNamedCodec.sizeHint(value, context)
    is CountBadge.Anonymous -> CountBadgeAnonymousCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x00 -> CountBadgeNamedCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x01 -> CountBadgeAnonymousCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "CountBadge.discriminator", bufferPosition = baseOffset, expected = "one of {0x00, 0x01}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
