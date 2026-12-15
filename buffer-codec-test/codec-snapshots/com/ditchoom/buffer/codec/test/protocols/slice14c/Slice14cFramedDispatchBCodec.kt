package com.ditchoom.buffer.codec.test.protocols.slice14c

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.LengthPrefixOverflowException
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object Slice14cFramedDispatchBCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): Slice14cFramedDispatch.B {
    val header = Slice14cTinyHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("B.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val messagePrefixRaw = buffer.readShort()
      val messagePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) messagePrefixRaw else swapBytes(messagePrefixRaw)).toUShort().toUInt()
      val messageLength = messagePrefix.toInt()
      val message = buffer.readText(messageLength, context.textPolicy())
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("B.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      Slice14cFramedDispatch.B(header = header, message = message)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: Slice14cTinyHeader,
    context: DecodeContext,
  ): Slice14cFramedDispatch.B {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("B.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val messagePrefixRaw = buffer.readShort()
      val messagePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) messagePrefixRaw else swapBytes(messagePrefixRaw)).toUShort().toUInt()
      val messageLength = messagePrefix.toInt()
      val message = buffer.readText(messageLength, context.textPolicy())
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("B.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      Slice14cFramedDispatch.B(header = header, message = message)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: Slice14cFramedDispatch.B,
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
    val messageSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val messageBodyStart = buffer.position()
    buffer.writeText(value.message, context.textPolicy())
    val messageEndPosition = buffer.position()
    val messageByteCount = messageEndPosition - messageBodyStart
    if (messageByteCount > 65_535) {
      throw EncodeException(fieldPath = "B.message", reason = """UTF-8 byte length ${messageByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(messageSizePosition)
    val messagePrefix = messageByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) messagePrefix.toShort() else swapBytes(messagePrefix.toShort()))
    buffer.position(messageEndPosition)
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: Slice14cFramedDispatch.B,
    context: EncodeContext,
  ) {
    val __messageContent = context.textPolicy().size(value.message)
    if (__messageContent > 65_535) throw LengthPrefixOverflowException("B.message", (__messageContent).bytes, (65_535L).bytes)
    val __messageBytes = 2 + __messageContent
    val __bodyBytes = 0 + __messageBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val __messagePrefix = (__messageBytes - 2).toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __messagePrefix.toShort() else swapBytes(__messagePrefix.toShort()))
    buffer.writeText(value.message, context.textPolicy())
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("B.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
