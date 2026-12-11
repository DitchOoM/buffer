package com.ditchoom.buffer.codec.test.protocols.lengthprefixedusecodec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.LengthPrefixedListEncoder
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.usecodecscalar.Le32LengthCodec
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int
import kotlin.collections.List

public object Le32PropertyBagCodec : Codec<Le32PropertyBag>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): Le32PropertyBag {
    val __propertiesOuterLimit = buffer.limit()
    val __propertiesLength = Le32LengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __propertiesLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("Le32PropertyBag.properties", buffer.position(), __propertiesLength.toLong(), buffer.remaining())
    }
    Le32LengthCodec.applyBound(buffer, __propertiesLength)
    if (buffer.limit() > __propertiesOuterLimit) {
      val __widenedLimit = buffer.limit()
      buffer.setLimit(__propertiesOuterLimit)
      throw DecodeException(
            fieldPath = "Le32PropertyBag.properties",
            bufferPosition = buffer.position(),
            expected = "applyBound to narrow within the enclosing limit " + __propertiesOuterLimit,
            actual = "limit " + __widenedLimit,
          )
    }
    val properties: List<PropertyEntry> = if (buffer.position() >= buffer.limit()) {
      buffer.setLimit(__propertiesOuterLimit)
      emptyList()
    } else {
      val __items = ArrayList<PropertyEntry>()
      try {
        while (buffer.position() < buffer.limit()) {
          __items += PropertyEntryCodec.decode(buffer, context)
        }
      } finally {
        buffer.setLimit(__propertiesOuterLimit)
      }
      __items
    }
    return Le32PropertyBag(properties = properties)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: Le32PropertyBag,
    context: EncodeContext,
  ) {
    var __propertiesBodyBytes = 0L
    var __propertiesAllExact = true
    for (__elem in value.properties) {
      __propertiesBodyBytes += PropertyEntryCodec.wireSize(__elem, context).fold(exact = { it }) { __propertiesAllExact = false; break }
    }
    if (__propertiesAllExact && __propertiesBodyBytes <= Int.MAX_VALUE) {
      Le32LengthCodec.encode(buffer, __propertiesBodyBytes.toUInt(), context)
      for (__elem in value.properties) {
        PropertyEntryCodec.encode(buffer, __elem, context)
      }
    } else {
      LengthPrefixedListEncoder.encode(buffer, BufferFactory.Default, Le32LengthCodec, value.properties, PropertyEntryCodec, context)
    }
  }

  override fun wireSize(`value`: Le32PropertyBag, context: EncodeContext): WireSize {
    var __propertiesBodyBytes = 0
    for (__elem in value.properties) {
      __propertiesBodyBytes += PropertyEntryCodec.wireSize(__elem, context).fold(exact = { it }) { return WireSize.Unknown }
    }
    val __propertiesSize = Le32LengthCodec.wireSize(__propertiesBodyBytes.toUInt(), context).fold(exact = { it }) { return WireSize.Unknown } + __propertiesBodyBytes
    return WireSize.exact(0 + __propertiesSize)
  }

  override fun sizeHint(`value`: Le32PropertyBag, context: EncodeContext): Int = 0

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = Le32LengthCodec.peekLength(stream, baseOffset + 0).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(0 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
