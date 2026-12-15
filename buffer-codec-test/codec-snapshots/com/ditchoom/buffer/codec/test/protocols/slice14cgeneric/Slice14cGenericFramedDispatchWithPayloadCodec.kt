package com.ditchoom.buffer.codec.test.protocols.slice14cgeneric

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.Decoder
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.LengthPrefixOverflowException
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.codec.StagedParts
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.test.protocols.slice14c.Slice14cTinyHeader
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int
import kotlin.String
import kotlin.Suppress

public class Slice14cGenericFramedDispatchWithPayloadCodec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): Slice14cGenericFramedDispatch.WithPayload<P> {
    val header = Slice14cTinyHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("WithPayload.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val topicPrefixRaw = buffer.readShort()
      val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
      val topicLength = topicPrefix.toInt()
      val topic = buffer.readText(topicLength, context.textPolicy())
      val payload = payloadCodec.decode(buffer, context)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("WithPayload.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      Slice14cGenericFramedDispatch.WithPayload<P>(header = header, topic = topic, payload = payload)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: Slice14cTinyHeader,
    context: DecodeContext,
  ): Slice14cGenericFramedDispatch.WithPayload<P> {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("WithPayload.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val topicPrefixRaw = buffer.readShort()
      val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
      val topicLength = topicPrefix.toInt()
      val topic = buffer.readText(topicLength, context.textPolicy())
      val payload = payloadCodec.decode(buffer, context)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("WithPayload.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      Slice14cGenericFramedDispatch.WithPayload<P>(header = header, topic = topic, payload = payload)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: Slice14cGenericFramedDispatch.WithPayload<P>,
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
    val topicSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val topicBodyStart = buffer.position()
    buffer.writeText(value.topic, context.textPolicy())
    val topicEndPosition = buffer.position()
    val topicByteCount = topicEndPosition - topicBodyStart
    if (topicByteCount > 65_535) {
      throw EncodeException(fieldPath = "WithPayload.topic", reason = """UTF-8 byte length ${topicByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(topicSizePosition)
    val topicPrefix = topicByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefix.toShort() else swapBytes(topicPrefix.toShort()))
    buffer.position(topicEndPosition)
    payloadCodec.encode(buffer, value.payload, context)
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: Slice14cGenericFramedDispatch.WithPayload<P>,
    context: EncodeContext,
  ) {
    val __topicContent = context.textPolicy().size(value.topic)
    if (__topicContent > 65_535) throw LengthPrefixOverflowException("WithPayload.topic", (__topicContent).bytes, (65_535L).bytes)
    val __topicBytes = 2 + __topicContent
    val __payloadContent = payloadCodec.wireSize(value.payload, context).exactBytesOrElse { return encodeIntoStaged(buffer, value, context) }
    val __payloadBytes = __payloadContent
    val __bodyBytes = 0 + __topicBytes + __payloadBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val __topicPrefix = (__topicBytes - 2).toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __topicPrefix.toShort() else swapBytes(__topicPrefix.toShort()))
    buffer.writeText(value.topic, context.textPolicy())
    payloadCodec.encode(buffer, value.payload, context)
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("WithPayload.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
  }

  @Suppress("NAME_SHADOWING")
  private fun encodeIntoStaged(
    buffer: WriteBuffer,
    `value`: Slice14cGenericFramedDispatch.WithPayload<P>,
    context: EncodeContext,
  ) {
    val __staged = StagedParts.acquire()
    try {
      val __topicContent = context.textPolicy().size(value.topic)
      if (__topicContent > 65_535) throw LengthPrefixOverflowException("WithPayload.topic", (__topicContent).bytes, (65_535L).bytes)
      val __topicBytes = 2 + __topicContent
      val __payloadContent = __staged.stage(payloadCodec, value.payload, context, buffer.byteOrder)
      val __payloadBytes = __payloadContent
      val __bodyBytes = 0 + __topicBytes + __payloadBytes
      buffer.writeUByte(value.header.raw)
      MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      val __topicPrefix = (__topicBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __topicPrefix.toShort() else swapBytes(__topicPrefix.toShort()))
      buffer.writeText(value.topic, context.textPolicy())
      __staged.writeNext(buffer)
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("WithPayload.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
    } finally {
      __staged.release()
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = Companion.frameSize(stream, baseOffset)

  public class Partial<P : Payload> internal constructor(
    public val `header`: Slice14cTinyHeader,
    public val topic: String,
    private val outerLimit: Int,
    private val buffer: ReadBuffer,
    private val context: DecodeContext,
  ) {
    public fun complete(payloadCodec: Decoder<P>): Slice14cGenericFramedDispatch.WithPayload<P> = try {
      val payload = payloadCodec.decode(buffer, context)
      Slice14cGenericFramedDispatch.WithPayload<P>(header = header, topic = topic, payload = payload)
    } finally {
      buffer.setLimit(outerLimit)
    }
  }

  public companion object : FrameDetector {
    override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })

    public fun <P : Payload> partial(buffer: ReadBuffer, context: DecodeContext): Partial<P> {
      val header = Slice14cTinyHeader(buffer.readUByte())
      val __framingOuterLimit = buffer.limit()
      val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
      if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
        throw FramedBodyTruncatedException("WithPayload.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
      }
      MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
      val topicPrefixRaw = buffer.readShort()
      val topicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) topicPrefixRaw else swapBytes(topicPrefixRaw)).toUShort().toUInt()
      val topicLength = topicPrefix.toInt()
      val topic = buffer.readText(topicLength, context.textPolicy())
      return Partial<P>(header = header, topic = topic, outerLimit = __framingOuterLimit, buffer = buffer, context = context)
    }
  }
}
