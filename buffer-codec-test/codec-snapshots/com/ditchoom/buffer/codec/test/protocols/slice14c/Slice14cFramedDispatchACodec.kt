package com.ditchoom.buffer.codec.test.protocols.slice14c

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.readUShort
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import com.ditchoom.buffer.writeUShort
import kotlin.Int

public object Slice14cFramedDispatchACodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): Slice14cFramedDispatch.A {
    val header = Slice14cTinyHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("A.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val a = buffer.readUByte()
      val b = buffer.readUShort()
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("A.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      Slice14cFramedDispatch.A(header = header, a = a, b = b)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: Slice14cTinyHeader,
    context: DecodeContext,
  ): Slice14cFramedDispatch.A {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("A.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val a = buffer.readUByte()
      val b = buffer.readUShort()
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("A.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      Slice14cFramedDispatch.A(header = header, a = a, b = b)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: Slice14cFramedDispatch.A,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer = FramedEncoder.encode(
    factory = factory,
    framingCodec = MqttRemainingLengthCodec,
    context = context,
    headerWireWidth = 1,
    writeHeader = { buffer ->
      buffer.writeUByte(value.header.raw)
    },
  ) { buffer ->
    buffer.writeUByte(value.a)
    buffer.writeUShort(value.b)
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: Slice14cFramedDispatch.A,
    context: EncodeContext,
  ) {
    val __bodyBytes = 3
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    buffer.writeUByte(value.a)
    buffer.writeUShort(value.b)
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("A.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
