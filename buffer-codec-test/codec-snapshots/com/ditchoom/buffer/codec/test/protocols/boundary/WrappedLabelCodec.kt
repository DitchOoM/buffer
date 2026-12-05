package com.ditchoom.buffer.codec.test.protocols.boundary

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DEFAULT_TEXT_POLICY
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.FrameTooLargeException
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int

public object WrappedLabelCodec : Codec<WrappedLabel> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): WrappedLabel {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val labelPrefixRaw = buffer.readShort()
    val labelPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) labelPrefixRaw else swapBytes(labelPrefixRaw)).toUShort().toUInt()
    val labelLength = labelPrefix.toInt()
    val label = buffer.readText(labelLength, __textPolicy)
    return WrappedLabel(label = label)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: WrappedLabel,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val labelSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val labelBodyStart = buffer.position()
    buffer.writeText(value.label, __textPolicy)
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

  override fun wireSize(`value`: WrappedLabel, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: WrappedLabel, context: EncodeContext): Int = 2 + value.label.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult {
    var __offset = 0
    if (stream.available() - baseOffset < __offset + 2) return PeekResult.NeedsMoreData
    val labelPrefixB0 = stream.peekByte(baseOffset + __offset).toInt() and 0xFF
    val labelPrefixB1 = stream.peekByte(baseOffset + __offset + 1).toInt() and 0xFF
    val labelPrefix = ((labelPrefixB0 shl 8) or labelPrefixB1).toUInt()
    if (labelPrefix > (Int.MAX_VALUE - __offset - 2).toUInt()) {
      throw FrameTooLargeException(declaredBytes = __offset.toLong() + 2 + labelPrefix.toLong(), maxBytes = Int.MAX_VALUE)
    }
    __offset += 2 + labelPrefix.toInt()
    return if (stream.available() - baseOffset >= __offset) PeekResult.Complete(__offset) else PeekResult.NeedsMoreData
  }
}
