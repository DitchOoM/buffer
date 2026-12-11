package com.ditchoom.buffer.codec.test.protocols.tls

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.RegionPastLimitException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object TlsHandshakeWithSealedBodyCodec : Codec<TlsHandshakeWithSealedBody>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(4.bytes) + WireSize.atLeast(ByteCount.ZERO)

  override fun wireSize(`value`: TlsHandshakeWithSealedBody, context: EncodeContext): WireSize = WireSize.exact(4.bytes) + WireSize.exact(value.length.toInt().bytes)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): TlsHandshakeWithSealedBody {
    val msgType = buffer.readUByte()
    val lengthB0 = buffer.readUByte().toUInt()
    val lengthB1 = buffer.readUByte().toUInt()
    val lengthB2 = buffer.readUByte().toUInt()
    val length = ((lengthB0 shl 16) or (lengthB1 shl 8) or lengthB2)
    if (length > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = length.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val bodyBytes = length.toInt()
    if (bodyBytes > buffer.remaining()) {
      throw RegionPastLimitException("TlsHandshakeWithSealedBody.body", buffer.position(), (bodyBytes).bytes, (buffer.remaining()).bytes)
    }
    val bodyOuterLimit = buffer.limit()
    buffer.setLimit(buffer.position() + bodyBytes)
    val body = try {
      TlsHandshakeSealedBodyCodec.decode(buffer, context)
    } finally {
      buffer.setLimit(bodyOuterLimit)
    }
    return TlsHandshakeWithSealedBody(msgType = msgType, length = length, body = body)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: TlsHandshakeWithSealedBody,
    context: EncodeContext,
  ) {
    buffer.writeUByte(value.msgType)
    if (value.length > ((1u shl 24) - 1u)) {
      throw EncodeException(fieldPath = "TlsHandshakeWithSealedBody.length", reason = "value exceeds @WireBytes(3) range (max 16777215)")
    }
    buffer.writeUByte(((value.length shr 16) and 0xFFu).toUByte())
    buffer.writeUByte(((value.length shr 8) and 0xFFu).toUByte())
    buffer.writeUByte((value.length and 0xFFu).toUByte())
    TlsHandshakeSealedBodyCodec.encode(buffer, value.body, context)
  }

  override fun sizeHint(`value`: TlsHandshakeWithSealedBody, context: EncodeContext): Int = 4

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 1) return FrameSize.NeedsMoreData
    __offset += 1
    if (stream.available() - baseOffset < __offset + 3) return FrameSize.NeedsMoreData
    val lengthB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val lengthB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val lengthB2 = stream.peekByte(baseOffset + __offset + 2).toInt() and 0xFF
    val length = ((lengthB0 shl 16) or (lengthB1 shl 8) or lengthB2).toUInt()
    __offset += 3
    if (length > Int.MAX_VALUE.toUInt()) {
      throw FrameTooLargeException(declaredBytes = length.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    val bodyBytes = length.toInt()
    if (bodyBytes < 0 || bodyBytes > Int.MAX_VALUE - __offset) {
      throw FrameTooLargeException(declaredBytes = if (bodyBytes < 0) bodyBytes.toLong() else __offset.toLong() + bodyBytes, maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += bodyBytes
    return FrameSize.declared(0, __offset.toLong())
  }
}
