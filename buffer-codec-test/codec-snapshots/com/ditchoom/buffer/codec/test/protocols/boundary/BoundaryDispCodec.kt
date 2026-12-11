package com.ditchoom.buffer.codec.test.protocols.boundary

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
import kotlin.Int

public object BoundaryDispCodec : BoundedCodec<BoundaryDisp>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + BoundaryDispNamedCodec.wireSize.or(BoundaryDispInheritsCodec.wireSize)

  override fun wireSize(`value`: BoundaryDisp, context: EncodeContext): WireSize = when (value) {
    is BoundaryDisp.Named -> WireSize.exact(1.bytes) + BoundaryDispNamedCodec.wireSize(value, context)
    is BoundaryDisp.Inherits -> WireSize.exact(1.bytes) + BoundaryDispInheritsCodec.wireSize(value, context)
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): BoundaryDisp {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x00 -> BoundaryDispNamedCodec.decode(buffer, context)
      0x01 -> BoundaryDispInheritsCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "BoundaryDisp.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x00, 0x01}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: BoundaryDisp,
    context: EncodeContext,
  ) {
    when (value) {
      is BoundaryDisp.Named -> {
        buffer.writeUByte(0x00.toUByte())
        BoundaryDispNamedCodec.encode(buffer, value, context)
      }
      is BoundaryDisp.Inherits -> {
        buffer.writeUByte(0x01.toUByte())
        BoundaryDispInheritsCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: BoundaryDisp, context: EncodeContext): Int = 1 + when (value) {
    is BoundaryDisp.Named -> BoundaryDispNamedCodec.sizeHint(value, context)
    is BoundaryDisp.Inherits -> BoundaryDispInheritsCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x00 -> BoundaryDispNamedCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x01 -> BoundaryDispInheritsCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "BoundaryDisp.discriminator", bufferPosition = baseOffset, expected = "one of {0x00, 0x01}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
