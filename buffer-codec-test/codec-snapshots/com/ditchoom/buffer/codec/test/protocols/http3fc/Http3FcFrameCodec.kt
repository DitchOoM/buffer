package com.ditchoom.buffer.codec.test.protocols.http3fc

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.ForwardCompatibleFactoryKey
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.stream.StreamProcessor
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.IllegalArgumentException
import kotlin.Int

public object Http3FcFrameCodec : FrameDetector {
  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 5

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 0
    1 -> 4
    2 -> 5
    3 -> 7
    4 -> 64
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    0, 4, 5, 7, 64 -> true
    else -> false
  }

  public fun decode(buffer: ReadBuffer, context: DecodeContext): Http3FcFrame {
    val discriminatorPosition = buffer.position()
    val __discriminator = Http3FcFrameTypeCodec.decode(buffer, context)
    buffer.position(discriminatorPosition)
    val __dispatchValue = __discriminator.type
    return when (__dispatchValue) {
      0 -> Http3FcFrameDataCodec.decode(buffer, context)
      4 -> Http3FcFrameSettingsCodec.decode(buffer, context)
      5 -> Http3FcFramePushPromiseCodec.decode(buffer, context)
      7 -> Http3FcFrameGoAwayCodec.decode(buffer, context)
      64 -> Http3FcFrameExtensionCodec.decode(buffer, context)
      else -> {
        buffer.position(discriminatorPosition)
        val __fcOpcode = Http3FcFrameTypeCodec.decode(buffer, context).raw
        val __fcLength = Http3FcLengthCodec.decode(buffer, context)
        if (declaredFrameBytes((0).bytes, __fcLength.toLong()) > buffer.remaining()) {
          throw FramedBodyTruncatedException("Unknown.@ForwardCompatible", buffer.position(), (__fcLength.toLong()).bytes, (buffer.remaining()).bytes)
        }
        val __fcFrameEnd = buffer.position() + __fcLength.toInt()
        val __fcFactory = context[ForwardCompatibleFactoryKey] ?: BufferFactory.managed()
        val __fcRaw = __fcFactory.allocate(__fcLength.toLong().bytes)
        val __fcSavedLimit = buffer.limit()
        buffer.setLimit(__fcFrameEnd)
        __fcRaw.write(buffer)
        buffer.setLimit(__fcSavedLimit)
        __fcRaw.resetForRead()
        Http3FcFrame.Unknown(opcode = __fcOpcode, raw = __fcRaw)
      }
    }
  }

  public fun encode(
    `value`: Http3FcFrame,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer = when (value) {
    is Http3FcFrame.Data -> Http3FcFrameDataCodec.encode(value, context, factory)
    is Http3FcFrame.Settings -> Http3FcFrameSettingsCodec.encode(value, context, factory)
    is Http3FcFrame.PushPromise -> Http3FcFramePushPromiseCodec.encode(value, context, factory)
    is Http3FcFrame.GoAway -> Http3FcFrameGoAwayCodec.encode(value, context, factory)
    is Http3FcFrame.Extension -> Http3FcFrameExtensionCodec.encode(value, context, factory)
    is Http3FcFrame.Unknown -> {
      val __fcHeader = Http3FcFrameType(value.opcode)
      val __fcHeaderRange = Http3FcFrameTypeCodec.wireSize(__fcHeader, context)
      if (!__fcHeaderRange.isExact) throw IllegalArgumentException("discriminator codec returned an unknown wire size for the preserved opcode")
      val __fcHeaderSize = __fcHeaderRange.min.inWholeBytes.toInt()
      FramedEncoder.encode(
        factory = factory,
        framingCodec = Http3FcLengthCodec,
        context = context,
        headerWireWidth = __fcHeaderSize,
        writeHeader = { __fcBuf -> Http3FcFrameTypeCodec.encode(__fcBuf, __fcHeader, context) },
      ) { __fcBuf ->
        __fcBuf.write(value.raw.slice())
      }
    }
  }

  /**
   * Writes [value]'s frame at [buffer]'s position, in place, through its variant's `encodeInto`.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: Http3FcFrame,
    context: EncodeContext,
  ) {
    when (value) {
      is Http3FcFrame.Data -> Http3FcFrameDataCodec.encodeInto(buffer, value, context)
      is Http3FcFrame.Settings -> Http3FcFrameSettingsCodec.encodeInto(buffer, value, context)
      is Http3FcFrame.PushPromise -> Http3FcFramePushPromiseCodec.encodeInto(buffer, value, context)
      is Http3FcFrame.GoAway -> Http3FcFrameGoAwayCodec.encodeInto(buffer, value, context)
      is Http3FcFrame.Extension -> Http3FcFrameExtensionCodec.encodeInto(buffer, value, context)
      is Http3FcFrame.Unknown -> {
        Http3FcFrameTypeCodec.encode(buffer, Http3FcFrameType(value.opcode), context)
        val __fcRaw = value.raw
        Http3FcLengthCodec.encode(buffer, __fcRaw.remaining().toUInt(), context)
        buffer.write(__fcRaw, __fcRaw.position(), __fcRaw.remaining())
      }
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize {
    val __headerWidth = Http3FcFrameTypeCodec.frameSize(stream, baseOffset + 0).fold(declared = { __h, __b -> __h + __b }, needsMoreData = { return FrameSize.NeedsMoreData }, unframed = { return FrameSize.Unframed })
    if (__headerWidth > stream.available() - baseOffset - 0) return FrameSize.NeedsMoreData
    val __headerWireWidth = __headerWidth.toInt()
    return Http3FcLengthCodec.peekLength(stream, baseOffset + __headerWireWidth).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(__headerWireWidth + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
  }
}
