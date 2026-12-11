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

public object ConnectionStatusCodec : BoundedCodec<ConnectionStatus>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + ConnectionStatusDisconnectedCodec.wireSize.or(ConnectionStatusConnectingCodec.wireSize).or(ConnectionStatusConnectedCodec.wireSize).or(ConnectionStatusFailedCodec.wireSize)

  override fun wireSize(`value`: ConnectionStatus, context: EncodeContext): WireSize = when (value) {
    is ConnectionStatus.Disconnected -> WireSize.exact(1.bytes) + ConnectionStatusDisconnectedCodec.wireSize(value, context)
    is ConnectionStatus.Connecting -> WireSize.exact(1.bytes) + ConnectionStatusConnectingCodec.wireSize(value, context)
    is ConnectionStatus.Connected -> WireSize.exact(1.bytes) + ConnectionStatusConnectedCodec.wireSize(value, context)
    is ConnectionStatus.Failed -> WireSize.exact(1.bytes) + ConnectionStatusFailedCodec.wireSize(value, context)
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): ConnectionStatus {
    val discriminatorPosition = buffer.position()
    val discriminator = buffer.readUByte().toInt()
    return when (discriminator) {
      0x00 -> ConnectionStatusDisconnectedCodec.decode(buffer, context)
      0x01 -> ConnectionStatusConnectingCodec.decode(buffer, context)
      0x02 -> ConnectionStatusConnectedCodec.decode(buffer, context)
      0x03 -> ConnectionStatusFailedCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "ConnectionStatus.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0x00, 0x01, 0x02, 0x03}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: ConnectionStatus,
    context: EncodeContext,
  ) {
    when (value) {
      is ConnectionStatus.Disconnected -> {
        buffer.writeUByte(0x00.toUByte())
        ConnectionStatusDisconnectedCodec.encode(buffer, value, context)
      }
      is ConnectionStatus.Connecting -> {
        buffer.writeUByte(0x01.toUByte())
        ConnectionStatusConnectingCodec.encode(buffer, value, context)
      }
      is ConnectionStatus.Connected -> {
        buffer.writeUByte(0x02.toUByte())
        ConnectionStatusConnectedCodec.encode(buffer, value, context)
      }
      is ConnectionStatus.Failed -> {
        buffer.writeUByte(0x03.toUByte())
        ConnectionStatusFailedCodec.encode(buffer, value, context)
      }
    }
  }

  override fun sizeHint(`value`: ConnectionStatus, context: EncodeContext): Int = 1 + when (value) {
    is ConnectionStatus.Disconnected -> ConnectionStatusDisconnectedCodec.sizeHint(value, context)
    is ConnectionStatus.Connecting -> ConnectionStatusConnectingCodec.sizeHint(value, context)
    is ConnectionStatus.Connected -> ConnectionStatusConnectedCodec.sizeHint(value, context)
    is ConnectionStatus.Failed -> ConnectionStatusFailedCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    if (stream.available() - baseOffset < 1) return FrameSize.NeedsMoreData
    val discriminator = stream.peekByte(baseOffset).toInt() and 0xFF
    return when (discriminator) {
      0x00 -> ConnectionStatusDisconnectedCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x01 -> ConnectionStatusConnectingCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x02 -> ConnectionStatusConnectedCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      0x03 -> ConnectionStatusFailedCodec.frameSize(stream, baseOffset + 1).fold(declared = { __h, __b -> FrameSize.declared(1 + __h, __b) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
      else -> {
        throw DecodeException(fieldPath = "ConnectionStatus.discriminator", bufferPosition = baseOffset, expected = "one of {0x00, 0x01, 0x02, 0x03}", actual = """0x${discriminator.toString(16).padStart(2, '0').uppercase()}""")
      }
    }
  }
}
