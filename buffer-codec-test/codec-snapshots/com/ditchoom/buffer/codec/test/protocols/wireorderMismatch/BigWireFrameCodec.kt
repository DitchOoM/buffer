package com.ditchoom.buffer.codec.test.protocols.wireorderMismatch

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

public object BigWireFrameCodec : BoundedCodec<BigWireFrame>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + BigWireFrameSampleCodec.wireSize.or(BigWireFrameStatusCodec.wireSize)

  override fun wireSize(`value`: BigWireFrame, context: EncodeContext): WireSize = when (value) {
    is BigWireFrame.Sample -> WireSize.exact(1.bytes) + BigWireFrameSampleCodec.wireSize(value, context)
    is BigWireFrame.Status -> WireSize.exact(1.bytes) + BigWireFrameStatusCodec.wireSize(value, context)
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): BigWireFrame {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x01 -> BigWireFrameSampleCodec.decode(buffer, context)
      0x02 -> BigWireFrameStatusCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "BigWireFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x01, 0x02}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: BigWireFrame,
    context: EncodeContext,
  ) {
    when (value) {
      is BigWireFrame.Sample -> {
        buffer.writeUByte(0x01.toUByte())
        BigWireFrameSampleCodec.encode(buffer, value, context)
      }
      is BigWireFrame.Status -> {
        buffer.writeUByte(0x02.toUByte())
        BigWireFrameStatusCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: BigWireFrame, context: EncodeContext): Int = 1 + when (value) {
    is BigWireFrame.Sample -> BigWireFrameSampleCodec.sizeHint(value, context)
    is BigWireFrame.Status -> BigWireFrameStatusCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x01 -> BigWireFrameSampleCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x02 -> BigWireFrameStatusCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "BigWireFrame.discriminator", bufferPosition = baseOffset, expected = "one of {0x01, 0x02}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
