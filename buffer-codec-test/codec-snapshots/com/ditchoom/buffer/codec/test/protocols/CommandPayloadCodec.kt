package com.ditchoom.buffer.codec.test.protocols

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

public object CommandPayloadCodec : BoundedCodec<CommandPayload>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + CommandPayloadSetRgbStateCodec.wireSize.or(CommandPayloadGetRgbStateCodec.wireSize).or(CommandPayloadResetDeviceCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 3

  override fun wireSize(`value`: CommandPayload, context: EncodeContext): WireSize = when (value) {
    is CommandPayload.SetRgbState -> WireSize.exact(1.bytes) + CommandPayloadSetRgbStateCodec.wireSize(value, context)
    is CommandPayload.GetRgbState -> WireSize.exact(1.bytes) + CommandPayloadGetRgbStateCodec.wireSize(value, context)
    is CommandPayload.ResetDevice -> WireSize.exact(1.bytes) + CommandPayloadResetDeviceCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 34
    1 -> 35
    2 -> 36
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0x22, 0x23, 0x24 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = firstByte and 0xFF

  override fun decode(buffer: ReadBuffer, context: DecodeContext): CommandPayload {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x22 -> CommandPayloadSetRgbStateCodec.decode(buffer, context)
      0x23 -> CommandPayloadGetRgbStateCodec.decode(buffer, context)
      0x24 -> CommandPayloadResetDeviceCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "CommandPayload.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x22, 0x23, 0x24}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: CommandPayload,
    context: EncodeContext,
  ) {
    when (value) {
      is CommandPayload.SetRgbState -> {
        buffer.writeUByte(0x22.toUByte())
        CommandPayloadSetRgbStateCodec.encode(buffer, value, context)
      }
      is CommandPayload.GetRgbState -> {
        buffer.writeUByte(0x23.toUByte())
        CommandPayloadGetRgbStateCodec.encode(buffer, value, context)
      }
      is CommandPayload.ResetDevice -> {
        buffer.writeUByte(0x24.toUByte())
        CommandPayloadResetDeviceCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: CommandPayload, context: EncodeContext): Int = 1 + when (value) {
    is CommandPayload.SetRgbState -> CommandPayloadSetRgbStateCodec.sizeHint(value, context)
    is CommandPayload.GetRgbState -> CommandPayloadGetRgbStateCodec.sizeHint(value, context)
    is CommandPayload.ResetDevice -> CommandPayloadResetDeviceCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x22 -> CommandPayloadSetRgbStateCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x23 -> CommandPayloadGetRgbStateCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x24 -> CommandPayloadResetDeviceCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "CommandPayload.discriminator", bufferPosition = baseOffset, expected = "one of {0x22, 0x23, 0x24}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
