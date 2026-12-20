package com.ditchoom.buffer.codec.test.protocols.http3

import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.test.protocols.quic.QuicVarintCodec
import com.ditchoom.buffer.stream.StreamProcessor
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public object Http3FrameCodec : Codec<Http3Frame>, FrameDetector {
  override val wireSize: WireSize =
      Http3FrameDataCodec.wireSize.or(Http3FrameHeadersCodec.wireSize).or(Http3FrameSettingsCodec.wireSize).or(Http3FrameExtensionCodec.wireSize)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 4

  override fun wireSize(`value`: Http3Frame, context: EncodeContext): WireSize = when (value) {
    is Http3Frame.Data -> Http3FrameDataCodec.wireSize(value, context)
    is Http3Frame.Headers -> Http3FrameHeadersCodec.wireSize(value, context)
    is Http3Frame.Settings -> Http3FrameSettingsCodec.wireSize(value, context)
    is Http3Frame.Extension -> Http3FrameExtensionCodec.wireSize(value, context)
  }

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 1
    2 -> 4
    3 -> 64
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 1, 4, 64 -> true
    else -> false
  }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Http3Frame {
    val discriminatorPosition = buffer.position()
    val __discriminator = Http3FrameTypeCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.type
    return when (__dispatchValue) {
      0 -> Http3FrameDataCodec.decode(buffer, context)
      1 -> Http3FrameHeadersCodec.decode(buffer, context)
      4 -> Http3FrameSettingsCodec.decode(buffer, context)
      64 -> Http3FrameExtensionCodec.decode(buffer, context)
      else -> {
        throw DecodeException(fieldPath = "Http3Frame.discriminator", bufferPosition = discriminatorPosition, expected = "one of {0, 1, 4, 64}", actual = """${__dispatchValue}""")
      }
    }
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Http3Frame,
    context: EncodeContext,
  ) {
    when (value) {
      is Http3Frame.Data -> Http3FrameDataCodec.encode(buffer, value, context)
      is Http3Frame.Headers -> Http3FrameHeadersCodec.encode(buffer, value, context)
      is Http3Frame.Settings -> Http3FrameSettingsCodec.encode(buffer, value, context)
      is Http3Frame.Extension -> Http3FrameExtensionCodec.encode(buffer, value, context)
    }
  }

  override fun sizeHint(`value`: Http3Frame, context: EncodeContext): Int = when (value) {
    is Http3Frame.Data -> Http3FrameDataCodec.sizeHint(value, context)
    is Http3Frame.Headers -> Http3FrameHeadersCodec.sizeHint(value, context)
    is Http3Frame.Settings -> Http3FrameSettingsCodec.sizeHint(value, context)
    is Http3Frame.Extension -> Http3FrameExtensionCodec.sizeHint(value, context)
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    val __discWidth = Http3FrameTypeCodec.frameSize(stream, baseOffset + 0).fold(declared = { __h, __b -> __h + __b }, needsMoreData = { return FrameSize.NeedsMoreData }, unframed = { return FrameSize.Unframed })
    if (__discWidth > stream.available() - baseOffset - 0) return FrameSize.NeedsMoreData
    val __dispatchValue = QuicVarintCodec.peekInteger(stream, baseOffset).fold(
      value = { __raw -> Http3FrameType(__raw.toULong()).type },
      needsMoreData = { return FrameSize.NeedsMoreData },
      notRepresentable = {
        val __discView = stream.peekBuffer(baseOffset, __discWidth.toInt()) ?: return FrameSize.NeedsMoreData
        try {
          Http3FrameTypeCodec.decode(__discView, DecodeContext.Empty).type
        } finally {
          (__discView as? PlatformBuffer)?.freeNativeMemory()
        }
      },
    )
    return when (__dispatchValue) {
      0 -> Http3FrameDataCodec.frameSize(stream, baseOffset)
      1 -> Http3FrameHeadersCodec.frameSize(stream, baseOffset)
      4 -> Http3FrameSettingsCodec.frameSize(stream, baseOffset)
      64 -> Http3FrameExtensionCodec.frameSize(stream, baseOffset)
      else -> {
        throw DecodeException(fieldPath = "Http3Frame.discriminator", bufferPosition = baseOffset, expected = "one of {0, 1, 4, 64}", actual = """${__dispatchValue}""")
      }
    }
  }
}
