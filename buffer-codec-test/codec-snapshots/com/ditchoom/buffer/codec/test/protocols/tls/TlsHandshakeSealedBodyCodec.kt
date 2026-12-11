package com.ditchoom.buffer.codec.test.protocols.tls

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

public object TlsHandshakeSealedBodyCodec : BoundedCodec<TlsHandshakeSealedBody>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + TlsHandshakeSealedBodyClientHelloCodec.wireSize.or(TlsHandshakeSealedBodyEndOfEarlyDataCodec.wireSize)

  override fun wireSize(`value`: TlsHandshakeSealedBody, context: EncodeContext): WireSize = when (value) {
    is TlsHandshakeSealedBody.ClientHello -> WireSize.exact(1.bytes) + TlsHandshakeSealedBodyClientHelloCodec.wireSize(value, context)
    is TlsHandshakeSealedBody.EndOfEarlyData -> WireSize.exact(1.bytes) + TlsHandshakeSealedBodyEndOfEarlyDataCodec.wireSize(value, context)
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): TlsHandshakeSealedBody {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x01 -> TlsHandshakeSealedBodyClientHelloCodec.decode(buffer, context)
      0x05 -> TlsHandshakeSealedBodyEndOfEarlyDataCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "TlsHandshakeSealedBody.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x01, 0x05}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: TlsHandshakeSealedBody,
    context: EncodeContext,
  ) {
    when (value) {
      is TlsHandshakeSealedBody.ClientHello -> {
        buffer.writeUByte(0x01.toUByte())
        TlsHandshakeSealedBodyClientHelloCodec.encode(buffer, value, context)
      }
      is TlsHandshakeSealedBody.EndOfEarlyData -> {
        buffer.writeUByte(0x05.toUByte())
        TlsHandshakeSealedBodyEndOfEarlyDataCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: TlsHandshakeSealedBody, context: EncodeContext): Int = 1 + when (value) {
    is TlsHandshakeSealedBody.ClientHello -> TlsHandshakeSealedBodyClientHelloCodec.sizeHint(value, context)
    is TlsHandshakeSealedBody.EndOfEarlyData -> TlsHandshakeSealedBodyEndOfEarlyDataCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x01 -> TlsHandshakeSealedBodyClientHelloCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x05 -> TlsHandshakeSealedBodyEndOfEarlyDataCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "TlsHandshakeSealedBody.discriminator", bufferPosition = baseOffset, expected = "one of {0x01, 0x05}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
