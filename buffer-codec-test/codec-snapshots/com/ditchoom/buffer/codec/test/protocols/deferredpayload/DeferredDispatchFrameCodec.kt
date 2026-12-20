package com.ditchoom.buffer.codec.test.protocols.deferredpayload

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public class DeferredDispatchFrameCodec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : Codec<DeferredDispatchFrame<P>>,
    FrameDetector {
  private val commandCodec: DeferredDispatchFrameCommandCodec<P> =
      DeferredDispatchFrameCommandCodec(payloadCodec)

  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + commandCodec.wireSize.or(DeferredDispatchFrameStatusCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  override fun wireSize(`value`: DeferredDispatchFrame<P>, context: EncodeContext): WireSize {
    @Suppress("UNCHECKED_CAST")
    return when (value) {
      is DeferredDispatchFrame.Command<*> -> WireSize.exact(1.bytes) + commandCodec.wireSize(value as DeferredDispatchFrame.Command<P>, context)
      is DeferredDispatchFrame.Status -> WireSize.exact(1.bytes) + DeferredDispatchFrameStatusCodec.wireSize(value, context)
    }
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 10
    1 -> 160
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0x0A, 0xA0 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = firstByte and 0xFF

  override fun decode(buffer: ReadBuffer, context: DecodeContext): DeferredDispatchFrame<P> {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x0A -> commandCodec.decode(buffer, context)
      0xA0 -> DeferredDispatchFrameStatusCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "DeferredDispatchFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x0A, 0xA0}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: DeferredDispatchFrame<P>,
    context: EncodeContext,
  ) {
    @Suppress("UNCHECKED_CAST")
    when (value) {
      is DeferredDispatchFrame.Command<*> -> {
        buffer.writeUByte(0x0A.toUByte())
        commandCodec.encode(buffer, value as DeferredDispatchFrame.Command<P>, context)
      }
      is DeferredDispatchFrame.Status -> {
        buffer.writeUByte(0xA0.toUByte())
        DeferredDispatchFrameStatusCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: DeferredDispatchFrame<P>, context: EncodeContext): Int {
    @Suppress("UNCHECKED_CAST")
    return 1 + when (value) {
      is DeferredDispatchFrame.Command<*> -> commandCodec.sizeHint(value as DeferredDispatchFrame.Command<P>, context)
      is DeferredDispatchFrame.Status -> DeferredDispatchFrameStatusCodec.sizeHint(value, context)
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x0A -> commandCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0xA0 -> DeferredDispatchFrameStatusCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "DeferredDispatchFrame.discriminator", bufferPosition = baseOffset, expected = "one of {0x0A, 0xA0}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
