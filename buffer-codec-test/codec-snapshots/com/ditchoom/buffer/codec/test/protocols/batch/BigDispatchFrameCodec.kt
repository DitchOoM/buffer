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
import kotlin.Int

public object BigDispatchFrameCodec : BoundedCodec<BigDispatchFrame>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + BigDispatchFrameTypeACodec.wireSize.or(BigDispatchFrameTypeBCodec.wireSize)

  override fun wireSize(`value`: BigDispatchFrame, context: EncodeContext): WireSize = when (value) {
    is BigDispatchFrame.TypeA -> WireSize.exact(1.bytes) + BigDispatchFrameTypeACodec.wireSize(value, context)
    is BigDispatchFrame.TypeB -> WireSize.exact(1.bytes) + BigDispatchFrameTypeBCodec.wireSize(value, context)
  }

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
