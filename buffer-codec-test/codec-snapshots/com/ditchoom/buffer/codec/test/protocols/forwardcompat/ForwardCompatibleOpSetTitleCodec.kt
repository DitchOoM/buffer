package com.ditchoom.buffer.codec.test.protocols.forwardcompat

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

public object ForwardCompatibleOpSetTitleCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): ForwardCompatibleOp.SetTitle {
    val header = OpCode(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("SetTitle.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val titlePrefixRaw = buffer.readShort()
      val titlePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) titlePrefixRaw else swapBytes(titlePrefixRaw)).toUShort().toUInt()
      val titleLength = titlePrefix.toInt()
      val title = buffer.readText(titleLength, context.textPolicy())
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("SetTitle.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      ForwardCompatibleOp.SetTitle(header = header, title = title)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: OpCode,
    context: DecodeContext,
  ): ForwardCompatibleOp.SetTitle {
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("SetTitle.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val titlePrefixRaw = buffer.readShort()
      val titlePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) titlePrefixRaw else swapBytes(titlePrefixRaw)).toUShort().toUInt()
      val titleLength = titlePrefix.toInt()
      val title = buffer.readText(titleLength, context.textPolicy())
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("SetTitle.@FramedBy", buffer.position(), (__framingLength.toLong()).bytes, (buffer.position() - __framingStart).bytes)
      }
      ForwardCompatibleOp.SetTitle(header = header, title = title)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: ForwardCompatibleOp.SetTitle,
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
    val titleSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val titleBodyStart = buffer.position()
    buffer.writeText(value.title, context.textPolicy())
    val titleEndPosition = buffer.position()
    val titleByteCount = titleEndPosition - titleBodyStart
    if (titleByteCount > 65_535) {
      throw EncodeException(fieldPath = "SetTitle.title", reason = """UTF-8 byte length ${titleByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(titleSizePosition)
    val titlePrefix = titleByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) titlePrefix.toShort() else swapBytes(titlePrefix.toShort()))
    buffer.position(titleEndPosition)
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: ForwardCompatibleOp.SetTitle,
    context: EncodeContext,
  ) {
    val __titleContent = context.textPolicy().size(value.title)
    if (__titleContent > 65_535) throw LengthPrefixOverflowException("SetTitle.title", (__titleContent).bytes, (65_535L).bytes)
    val __titleBytes = 2 + __titleContent
    val __bodyBytes = 0 + __titleBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val __titlePrefix = (__titleBytes - 2).toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __titlePrefix.toShort() else swapBytes(__titlePrefix.toShort()))
    buffer.writeText(value.title, context.textPolicy())
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("SetTitle.@FramedBy", (__bodyBytes).bytes, (__written).bytes)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
