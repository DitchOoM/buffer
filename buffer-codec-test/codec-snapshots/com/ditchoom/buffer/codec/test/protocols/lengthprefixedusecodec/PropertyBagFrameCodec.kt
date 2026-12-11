package com.ditchoom.buffer.codec.test.protocols.lengthprefixedusecodec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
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
import com.ditchoom.buffer.codec.LengthPrefixedListEncoder
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.sizeBehindPrefix
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int
import kotlin.collections.List

public object PropertyBagFrameCodec : Codec<PropertyBagFrame>, FrameDetector {
  override val wireSize: WireSize =
      MqttRemainingLengthCodec.wireSize + PropertyEntryCodec.wireSize.repeatedAtLeast(0)

  override fun wireSize(`value`: PropertyBagFrame, context: EncodeContext): WireSize = MqttRemainingLengthCodec.sizeBehindPrefix(PropertyEntryCodec.wireSize.repeated(value.properties.size, value.properties.size), context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): PropertyBagFrame {
    val __propertiesOuterLimit = buffer.limit()
    val __propertiesLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes((0).bytes, __propertiesLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("PropertyBagFrame.properties", buffer.position(), (__propertiesLength.toLong()).bytes, (buffer.remaining()).bytes)
    }
    MqttRemainingLengthCodec.applyBound(buffer, __propertiesLength)
    if (buffer.limit() > __propertiesOuterLimit) {
      val __widenedLimit = buffer.limit()
      buffer.setLimit(__propertiesOuterLimit)
      throw DecodeException(
            fieldPath = "PropertyBagFrame.properties",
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
    return PropertyBagFrame(properties = properties)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: PropertyBagFrame,
    context: EncodeContext,
  ) {
    var __propertiesBodyBytes = 0L
    var __propertiesAllExact = true
    for (__elem in value.properties) {
      val __elemRange = PropertyEntryCodec.wireSize(__elem, context)
      if (!__elemRange.isExact) {
        __propertiesAllExact = false
        break
      }
      __propertiesBodyBytes += __elemRange.min.inWholeBytes
    }
    if (__propertiesAllExact && __propertiesBodyBytes <= Int.MAX_VALUE) {
      MqttRemainingLengthCodec.encode(buffer, __propertiesBodyBytes.toUInt(), context)
      for (__elem in value.properties) {
        PropertyEntryCodec.encode(buffer, __elem, context)
      }
    } else {
      LengthPrefixedListEncoder.encode(buffer, BufferFactory.Default, MqttRemainingLengthCodec, value.properties, PropertyEntryCodec, context)
    }
  }

  override fun sizeHint(`value`: PropertyBagFrame, context: EncodeContext): Int = 0

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 0).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(0 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
