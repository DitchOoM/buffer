package com.ditchoom.buffer.codec.test.protocols.http3fc

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodedSizeMismatchException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyLengthMismatchException
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.StagedParts
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.quic.QuicVarintCodec
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.IllegalArgumentException
import kotlin.Int
import kotlin.Suppress

public object Http3FcFramePushPromiseCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): Http3FcFrame.PushPromise {
    val frameType = Http3FcFrameTypeCodec.decode(buffer, context)
    val __framingOuterLimit = buffer.limit()
    val __framingLength = Http3FcLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("PushPromise.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    Http3FcLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val pushId = QuicVarintCodec.decode(buffer, context)
      val encodedFieldSection = RawBytesCodec.decode(buffer, context)
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("PushPromise.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      Http3FcFrame.PushPromise(frameType = frameType, pushId = pushId, encodedFieldSection = encodedFieldSection)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: Http3FcFrame.PushPromise,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer {
    val __framingHeaderRange = Http3FcFrameTypeCodec.wireSize(value.frameType, context)
    if (!__framingHeaderRange.isExact) throw IllegalArgumentException("framing header codec returned an unknown wire size for PushPromise.frameType")
    val __framingHeaderSize = __framingHeaderRange.min.inWholeBytes.toInt()
    return FramedEncoder.encode(
      factory = factory,
      framingCodec = Http3FcLengthCodec,
      context = context,
      headerWireWidth = __framingHeaderSize,
      writeHeader = { buffer ->
        Http3FcFrameTypeCodec.encode(buffer, value.frameType, context)
      },
    ) { buffer ->
      QuicVarintCodec.encode(buffer, value.pushId, context)
      RawBytesCodec.encode(buffer, value.encodedFieldSection, context)
    }
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: Http3FcFrame.PushPromise,
    context: EncodeContext,
  ) {
    val __pushIdContentRange = QuicVarintCodec.wireSize(value.pushId, context)
    if (!__pushIdContentRange.isExact) return encodeIntoStaged(buffer, value, context)
    val __pushIdContent = __pushIdContentRange.min.inWholeBytes.toInt()
    val __pushIdBytes = __pushIdContent
    val __encodedFieldSectionContentRange = RawBytesCodec.wireSize(value.encodedFieldSection, context)
    if (!__encodedFieldSectionContentRange.isExact) return encodeIntoStaged(buffer, value, context)
    val __encodedFieldSectionContent = __encodedFieldSectionContentRange.min.inWholeBytes.toInt()
    val __encodedFieldSectionBytes = __encodedFieldSectionContent
    val __bodyBytes = 0 + __pushIdBytes + __encodedFieldSectionBytes
    Http3FcFrameTypeCodec.encode(buffer, value.frameType, context)
    Http3FcLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    QuicVarintCodec.encode(buffer, value.pushId, context)
    RawBytesCodec.encode(buffer, value.encodedFieldSection, context)
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("PushPromise.@FramedBy", __bodyBytes, __written)
  }

  @Suppress("NAME_SHADOWING")
  private fun encodeIntoStaged(
    buffer: WriteBuffer,
    `value`: Http3FcFrame.PushPromise,
    context: EncodeContext,
  ) {
    val __staged = StagedParts.acquire()
    try {
      val __pushIdContent = __staged.stage(QuicVarintCodec, value.pushId, context, buffer.byteOrder)
      val __pushIdBytes = __pushIdContent
      val __encodedFieldSectionContent = __staged.stage(RawBytesCodec, value.encodedFieldSection, context, buffer.byteOrder)
      val __encodedFieldSectionBytes = __encodedFieldSectionContent
      val __bodyBytes = 0 + __pushIdBytes + __encodedFieldSectionBytes
      Http3FcFrameTypeCodec.encode(buffer, value.frameType, context)
      Http3FcLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      __staged.writeNext(buffer)
      __staged.writeNext(buffer)
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("PushPromise.@FramedBy", __bodyBytes, __written)
    } finally {
      __staged.release()
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    val __headerWidth = Http3FcFrameTypeCodec.frameSize(stream, baseOffset + 0).fold(declared = { __h, __b -> __h + __b }, needsMoreData = { return FrameSize.NeedsMoreData }, unframed = { return FrameSize.Unframed })
    if (__headerWidth > stream.available() - baseOffset - 0) return FrameSize.NeedsMoreData
    val __headerWireWidth = __headerWidth.toInt()
    return Http3FcLengthCodec.peekLength(stream, baseOffset + __headerWireWidth).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(__headerWireWidth + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
  }
}
