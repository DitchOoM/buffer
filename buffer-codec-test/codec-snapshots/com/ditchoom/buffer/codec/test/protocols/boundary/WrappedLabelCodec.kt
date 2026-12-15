package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundedCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int

public object WrappedLabelCodec : BoundedCodec<WrappedLabel>, FrameDetector {
  override val wireSize: WireSize = WireSize.exact(2.bytes) + WireSize.atMost(65_535.bytes)

  override fun wireSize(`value`: WrappedLabel, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.text(value.label.length, Utf8.Strict)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): WrappedLabel {
    val labelPrefixRaw = buffer.readShort()
    val labelPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) labelPrefixRaw else swapBytes(labelPrefixRaw)).toUShort().toUInt()
    val labelLength = labelPrefix.toInt()
    val label = buffer.readText(labelLength, context.textPolicy())
    return WrappedLabel(label = label)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WrappedLabel,
    context: EncodeContext,
  ) {
    val labelSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val labelBodyStart = buffer.position()
    buffer.writeText(value.label, context.textPolicy())
    val labelEndPosition = buffer.position()
    val labelByteCount = labelEndPosition - labelBodyStart
    if (labelByteCount > 65_535) {
      throw EncodeException(fieldPath = "WrappedLabel.label", reason = """UTF-8 byte length ${labelByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(labelSizePosition)
    val labelPrefix = labelByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) labelPrefix.toShort() else swapBytes(labelPrefix.toShort()))
    buffer.position(labelEndPosition)
  }

  override fun sizeHint(`value`: WrappedLabel, context: EncodeContext): Int = 2 + value.label.length

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return FrameSize.NeedsMoreData
    val labelPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val labelPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val labelPrefix = ((labelPrefixB0 shl 8) or labelPrefixB1).toUInt()
    if (labelPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + labelPrefix.toLong(), maxBytes = (Int.MAX_VALUE).bytes)
    }
    __offset += 2 + labelPrefix.toInt()
    return FrameSize.declared(0, __offset.toLong())
  }
}
