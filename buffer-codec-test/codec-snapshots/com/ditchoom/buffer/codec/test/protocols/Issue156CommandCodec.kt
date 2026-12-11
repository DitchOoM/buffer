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
import kotlin.Int

public object Issue156CommandCodec : BoundedCodec<Issue156Command>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + Issue156CommandLedStateSetCodec.wireSize

  override fun wireSize(`value`: Issue156Command, context: EncodeContext): WireSize = when (value) {
    is Issue156Command.LedStateSet -> WireSize.exact(1.bytes) + Issue156CommandLedStateSetCodec.wireSize(value, context)
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Issue156Command {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x20 -> Issue156CommandLedStateSetCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "Issue156Command.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x20}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Issue156Command,
    context: EncodeContext,
  ) {
    when (value) {
      is Issue156Command.LedStateSet -> {
        buffer.writeUByte(0x20.toUByte())
        Issue156CommandLedStateSetCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: Issue156Command, context: EncodeContext): Int = 1 + when (value) {
    is Issue156Command.LedStateSet -> Issue156CommandLedStateSetCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x20 -> Issue156CommandLedStateSetCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "Issue156Command.discriminator", bufferPosition = baseOffset, expected = "one of {0x20}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
