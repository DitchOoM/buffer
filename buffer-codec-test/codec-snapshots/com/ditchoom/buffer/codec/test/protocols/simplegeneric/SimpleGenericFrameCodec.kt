package com.ditchoom.buffer.codec.test.protocols.simplegeneric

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
import kotlin.Int

public class SimpleGenericFrameCodec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : Codec<SimpleGenericFrame<P>>,
    FrameDetector {
  private val commandCodec: SimpleGenericFrameCommandCodec<P> =
      SimpleGenericFrameCommandCodec(payloadCodec)

  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + commandCodec.wireSize.or(SimpleGenericFrameStatusCodec.wireSize)

  override fun wireSize(`value`: SimpleGenericFrame<P>, context: EncodeContext): WireSize {
    @Suppress("UNCHECKED_CAST")
    return when (value) {
      is SimpleGenericFrame.Command<*> -> WireSize.exact(1.bytes) + commandCodec.wireSize(value as SimpleGenericFrame.Command<P>, context)
      is SimpleGenericFrame.Status -> WireSize.exact(1.bytes) + SimpleGenericFrameStatusCodec.wireSize(value, context)
    }
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): SimpleGenericFrame<P> {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x0A -> commandCodec.decode(buffer, context)
      0xA0 -> SimpleGenericFrameStatusCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "SimpleGenericFrame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x0A, 0xA0}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SimpleGenericFrame<P>,
    context: EncodeContext,
  ) {
    @Suppress("UNCHECKED_CAST")
    when (value) {
      is SimpleGenericFrame.Command<*> -> {
        buffer.writeUByte(0x0A.toUByte())
        commandCodec.encode(buffer, value as SimpleGenericFrame.Command<P>, context)
      }
      is SimpleGenericFrame.Status -> {
        buffer.writeUByte(0xA0.toUByte())
        SimpleGenericFrameStatusCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: SimpleGenericFrame<P>, context: EncodeContext): Int {
    @Suppress("UNCHECKED_CAST")
    return 1 + when (value) {
      is SimpleGenericFrame.Command<*> -> commandCodec.sizeHint(value as SimpleGenericFrame.Command<P>, context)
      is SimpleGenericFrame.Status -> SimpleGenericFrameStatusCodec.sizeHint(value, context)
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x0A -> FrameSize.Unframed
      0xA0 -> SimpleGenericFrameStatusCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "SimpleGenericFrame.discriminator", bufferPosition = baseOffset, expected = "one of {0x0A, 0xA0}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
