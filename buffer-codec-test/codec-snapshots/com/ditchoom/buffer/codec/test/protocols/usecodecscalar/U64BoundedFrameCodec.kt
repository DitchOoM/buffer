package com.ditchoom.buffer.codec.test.protocols.usecodecscalar

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryDataCodec
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int
import kotlin.Short
import kotlin.ULong

public object U64BoundedFrameCodec : Codec<U64BoundedFrame>, FrameDetector {
  override val wireSize: WireSize =
      WireSize.exact(2.bytes) + Be64LengthCodec.wireSize + BinaryDataCodec.wireSize

  override fun wireSize(`value`: U64BoundedFrame, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + Be64LengthCodec.wireSize(value.length, context) + BinaryDataCodec.wireSize(value.payload, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): U64BoundedFrame {
    val tag = buffer.readShort()
    val __lengthOuterLimit = buffer.limit()
    val length = Be64LengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, length) > buffer.remaining()) {
      throw FramedBodyTruncatedException("U64BoundedFrame.length", buffer.position(), (length.toLong()).bytes, (buffer.remaining()).bytes)
    }
    Be64LengthCodec.applyBound(buffer, length)
    if (buffer.limit() > __lengthOuterLimit) {
      val __widenedLimit = buffer.limit()
      buffer.setLimit(__lengthOuterLimit)
      throw DecodeException(
            fieldPath = "U64BoundedFrame.length",
            bufferPosition = buffer.position(),
            expected = "applyBound to narrow within the enclosing limit " + __lengthOuterLimit,
            actual = "limit " + __widenedLimit,
          )
    }
    return try {
      val payload = BinaryDataCodec.decode(buffer, context)
      U64BoundedFrame(tag = tag, length = length, payload = payload)
    } finally {
      buffer.setLimit(__lengthOuterLimit)
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: U64BoundedFrame,
    context: EncodeContext,
  ) {
    buffer.writeShort(value.tag)
    Be64LengthCodec.encode(buffer, value.length, context)
    BinaryDataCodec.encode(buffer, value.payload, context)
  }

  override fun sizeHint(`value`: U64BoundedFrame, context: EncodeContext): Int = 2

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = Be64LengthCodec.peekLength(stream, baseOffset + 2).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(2 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })

  public fun partial(buffer: ReadBuffer, context: DecodeContext): Partial {
    val tag = buffer.readShort()
    val __lengthOuterLimit = buffer.limit()
    val length = Be64LengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, length) > buffer.remaining()) {
      throw FramedBodyTruncatedException("U64BoundedFrame.length", buffer.position(), (length.toLong()).bytes, (buffer.remaining()).bytes)
    }
    Be64LengthCodec.applyBound(buffer, length)
    if (buffer.limit() > __lengthOuterLimit) {
      val __widenedLimit = buffer.limit()
      buffer.setLimit(__lengthOuterLimit)
      throw DecodeException(
            fieldPath = "U64BoundedFrame.length",
            bufferPosition = buffer.position(),
            expected = "applyBound to narrow within the enclosing limit " + __lengthOuterLimit,
            actual = "limit " + __widenedLimit,
          )
    }
    return Partial(tag = tag, length = length, outerLimit = __lengthOuterLimit, buffer = buffer, context = context)
  }

  public class Partial internal constructor(
    public val tag: Short,
    public val length: ULong,
    private val outerLimit: Int,
    private val buffer: ReadBuffer,
    private val context: DecodeContext,
  ) {
    public fun complete(): U64BoundedFrame = try {
      val payload = BinaryDataCodec.decode(buffer, context)
      U64BoundedFrame(tag = tag, length = length, payload = payload)
    } finally {
      buffer.setLimit(outerLimit)
    }
  }
}
