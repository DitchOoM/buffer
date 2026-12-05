package com.ditchoom.buffer.codec.test.protocols.forwardcompat

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.DEFAULT_TEXT_POLICY
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.LengthPrefixOverflowException
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int
import kotlin.Throwable

public object ForwardCompatibleOpSetTitleCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): ForwardCompatibleOp.SetTitle {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val header = OpCode(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("SetTitle.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val titlePrefixRaw = buffer.readShort()
      val titlePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) titlePrefixRaw else swapBytes(titlePrefixRaw)).toUShort().toUInt()
      val titleLength = titlePrefix.toInt()
      val title = buffer.readText(titleLength, __textPolicy)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("SetTitle.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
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
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("SetTitle.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val titlePrefixRaw = buffer.readShort()
      val titlePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) titlePrefixRaw else swapBytes(titlePrefixRaw)).toUShort().toUInt()
      val titleLength = titlePrefix.toInt()
      val title = buffer.readText(titleLength, __textPolicy)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("SetTitle.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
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
  ): ReadBuffer {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    return FramedEncoder.encode(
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
      buffer.writeText(value.title, __textPolicy)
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
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: ForwardCompatibleOp.SetTitle,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val __titleContent = __textPolicy.size(value.title)
    if (__titleContent > 65_535) throw LengthPrefixOverflowException("SetTitle.title", __titleContent, 65_535L)
    val __titleBytes = 2 + __titleContent
    val __bodyBytes = 0 + __titleBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val __titlePrefix = (__titleBytes - 2).toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __titlePrefix.toShort() else swapBytes(__titlePrefix.toShort()))
    buffer.writeText(value.title, __textPolicy)
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("SetTitle.@FramedBy", __bodyBytes, __written)
  }

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    if (stream.available() - baseOffset < 2) return PeekResult.NeedsMoreData
    val __framingPeek = stream.peekBuffer(baseOffset + 1, 5) ?: return PeekResult.NeedsMoreData
    try {
      val __framingPeekStart = __framingPeek.position()
      val __framingLength = try {
        MqttRemainingLengthCodec.decode(__framingPeek, DecodeContext.Empty)
      } catch (__e: Throwable) {
        when (__e::class.simpleName) {
          "BufferUnderflowException", "IndexOutOfBoundsException", "ArrayIndexOutOfBoundsException" -> return PeekResult.NeedsMoreData
          else -> throw __e
        }
      }
      val __framingPrefixWidth = __framingPeek.position() - __framingPeekStart
      val __total = declaredFrameBytes(1 + __framingPrefixWidth, __framingLength.toLong())
      return if (stream.available() - baseOffset >= __total) PeekResult.Complete(__total) else PeekResult.NeedsMoreData
    } finally {
      (__framingPeek as? PlatformBuffer)?.freeNativeMemory()
    }
  }
}
