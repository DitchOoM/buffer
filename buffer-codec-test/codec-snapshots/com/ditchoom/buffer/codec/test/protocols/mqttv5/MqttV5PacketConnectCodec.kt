package com.ditchoom.buffer.codec.test.protocols.mqttv5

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
import com.ditchoom.buffer.codec.RegionPastLimitException
import com.ditchoom.buffer.codec.StagedParts
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.WhenFieldMissingException
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttConnectFlags
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryData
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryDataCodec
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.swapBytes
import kotlin.Int
import kotlin.String
import kotlin.Suppress
import kotlin.Throwable

public object MqttV5PacketConnectCodec : FrameDetector {
  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Packet.Connect {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val header = MqttFixedHeader(buffer.readUByte())
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("Connect.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val protocolNamePrefixRaw = buffer.readShort()
      val protocolNamePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) protocolNamePrefixRaw else swapBytes(protocolNamePrefixRaw)).toUShort().toUInt()
      val protocolNameLength = protocolNamePrefix.toInt()
      val protocolName = buffer.readText(protocolNameLength, __textPolicy)
      val protocolLevel = buffer.readUByte()
      val connectFlags = MqttConnectFlags(buffer.readUByte())
      val keepAliveSecondsRaw = buffer.readShort()
      val keepAliveSeconds = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) keepAliveSecondsRaw else swapBytes(keepAliveSecondsRaw)).toUShort()
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val clientIdPrefixRaw = buffer.readShort()
      val clientIdPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) clientIdPrefixRaw else swapBytes(clientIdPrefixRaw)).toUShort().toUInt()
      val clientIdLength = clientIdPrefix.toInt()
      val clientId = buffer.readText(clientIdLength, __textPolicy)
      val willProperties: V5PropertyBag? = if (connectFlags.willPresent) V5PropertyBagCodec.decode(buffer, context) else null
      val willTopic: String? = if (connectFlags.willPresent) {
        val willTopicPrefixRaw = buffer.readShort()
        val willTopicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) willTopicPrefixRaw else swapBytes(willTopicPrefixRaw)).toUShort().toUInt()
        val willTopicLength = willTopicPrefix.toInt()
        buffer.readText(willTopicLength, __textPolicy)
      } else {
        null
      }
      val willPayload: BinaryData? = if (connectFlags.willPresent) {
        val willPayloadPrefixRaw = buffer.readShort()
        val willPayloadPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) willPayloadPrefixRaw else swapBytes(willPayloadPrefixRaw)).toUShort().toUInt()
        val willPayloadLength = willPayloadPrefix.toInt()
        if (willPayloadLength > buffer.remaining()) {
          throw RegionPastLimitException("Connect.willPayload", buffer.position(), willPayloadLength, buffer.remaining())
        }
        val __willPayloadOuterLimit = buffer.limit()
        buffer.setLimit(buffer.position() + willPayloadLength)
        try {
          BinaryDataCodec.decode(buffer, context)
        } finally {
          buffer.setLimit(__willPayloadOuterLimit)
        }
      } else {
        null
      }
      val username: String? = if (connectFlags.usernamePresent) {
        val usernamePrefixRaw = buffer.readShort()
        val usernamePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) usernamePrefixRaw else swapBytes(usernamePrefixRaw)).toUShort().toUInt()
        val usernameLength = usernamePrefix.toInt()
        buffer.readText(usernameLength, __textPolicy)
      } else {
        null
      }
      val password: BinaryData? = if (connectFlags.passwordPresent) {
        val passwordPrefixRaw = buffer.readShort()
        val passwordPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) passwordPrefixRaw else swapBytes(passwordPrefixRaw)).toUShort().toUInt()
        val passwordLength = passwordPrefix.toInt()
        if (passwordLength > buffer.remaining()) {
          throw RegionPastLimitException("Connect.password", buffer.position(), passwordLength, buffer.remaining())
        }
        val __passwordOuterLimit = buffer.limit()
        buffer.setLimit(buffer.position() + passwordLength)
        try {
          BinaryDataCodec.decode(buffer, context)
        } finally {
          buffer.setLimit(__passwordOuterLimit)
        }
      } else {
        null
      }
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("Connect.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.Connect(header = header, protocolName = protocolName, protocolLevel = protocolLevel, connectFlags = connectFlags, keepAliveSeconds = keepAliveSeconds, properties = properties, clientId = clientId, willProperties = willProperties, willTopic = willTopic, willPayload = willPayload, username = username, password = password)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  internal fun decodeAfterHeader(
    buffer: ReadBuffer,
    `header`: MqttFixedHeader,
    context: DecodeContext,
  ): MqttV5Packet.Connect {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val __framingOuterLimit = buffer.limit()
    val __framingLength = MqttRemainingLengthCodec.decode(buffer, context)
    if (declaredFrameBytes(0, __framingLength.toLong()) > buffer.remaining()) {
      throw FramedBodyTruncatedException("Connect.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.remaining())
    }
    MqttRemainingLengthCodec.applyBound(buffer, __framingLength)
    val __framingStart = buffer.position()
    val __framingBound = __framingStart + __framingLength.toInt()
    return try {
      val protocolNamePrefixRaw = buffer.readShort()
      val protocolNamePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) protocolNamePrefixRaw else swapBytes(protocolNamePrefixRaw)).toUShort().toUInt()
      val protocolNameLength = protocolNamePrefix.toInt()
      val protocolName = buffer.readText(protocolNameLength, __textPolicy)
      val protocolLevel = buffer.readUByte()
      val connectFlags = MqttConnectFlags(buffer.readUByte())
      val keepAliveSecondsRaw = buffer.readShort()
      val keepAliveSeconds = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) keepAliveSecondsRaw else swapBytes(keepAliveSecondsRaw)).toUShort()
      val properties = V5PropertyBagCodec.decode(buffer, context)
      val clientIdPrefixRaw = buffer.readShort()
      val clientIdPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) clientIdPrefixRaw else swapBytes(clientIdPrefixRaw)).toUShort().toUInt()
      val clientIdLength = clientIdPrefix.toInt()
      val clientId = buffer.readText(clientIdLength, __textPolicy)
      val willProperties: V5PropertyBag? = if (connectFlags.willPresent) V5PropertyBagCodec.decode(buffer, context) else null
      val willTopic: String? = if (connectFlags.willPresent) {
        val willTopicPrefixRaw = buffer.readShort()
        val willTopicPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) willTopicPrefixRaw else swapBytes(willTopicPrefixRaw)).toUShort().toUInt()
        val willTopicLength = willTopicPrefix.toInt()
        buffer.readText(willTopicLength, __textPolicy)
      } else {
        null
      }
      val willPayload: BinaryData? = if (connectFlags.willPresent) {
        val willPayloadPrefixRaw = buffer.readShort()
        val willPayloadPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) willPayloadPrefixRaw else swapBytes(willPayloadPrefixRaw)).toUShort().toUInt()
        val willPayloadLength = willPayloadPrefix.toInt()
        if (willPayloadLength > buffer.remaining()) {
          throw RegionPastLimitException("Connect.willPayload", buffer.position(), willPayloadLength, buffer.remaining())
        }
        val __willPayloadOuterLimit = buffer.limit()
        buffer.setLimit(buffer.position() + willPayloadLength)
        try {
          BinaryDataCodec.decode(buffer, context)
        } finally {
          buffer.setLimit(__willPayloadOuterLimit)
        }
      } else {
        null
      }
      val username: String? = if (connectFlags.usernamePresent) {
        val usernamePrefixRaw = buffer.readShort()
        val usernamePrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) usernamePrefixRaw else swapBytes(usernamePrefixRaw)).toUShort().toUInt()
        val usernameLength = usernamePrefix.toInt()
        buffer.readText(usernameLength, __textPolicy)
      } else {
        null
      }
      val password: BinaryData? = if (connectFlags.passwordPresent) {
        val passwordPrefixRaw = buffer.readShort()
        val passwordPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) passwordPrefixRaw else swapBytes(passwordPrefixRaw)).toUShort().toUInt()
        val passwordLength = passwordPrefix.toInt()
        if (passwordLength > buffer.remaining()) {
          throw RegionPastLimitException("Connect.password", buffer.position(), passwordLength, buffer.remaining())
        }
        val __passwordOuterLimit = buffer.limit()
        buffer.setLimit(buffer.position() + passwordLength)
        try {
          BinaryDataCodec.decode(buffer, context)
        } finally {
          buffer.setLimit(__passwordOuterLimit)
        }
      } else {
        null
      }
      if (buffer.position() != __framingBound) {
        throw FramedBodyLengthMismatchException("Connect.@FramedBy", buffer.position(), __framingLength.toLong(), buffer.position() - __framingStart)
      }
      MqttV5Packet.Connect(header = header, protocolName = protocolName, protocolLevel = protocolLevel, connectFlags = connectFlags, keepAliveSeconds = keepAliveSeconds, properties = properties, clientId = clientId, willProperties = willProperties, willTopic = willTopic, willPayload = willPayload, username = username, password = password)
    } finally {
      buffer.setLimit(__framingOuterLimit)
    }
  }

  public fun encode(
    `value`: MqttV5Packet.Connect,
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
      val protocolNameSizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val protocolNameBodyStart = buffer.position()
      buffer.writeText(value.protocolName, __textPolicy)
      val protocolNameEndPosition = buffer.position()
      val protocolNameByteCount = protocolNameEndPosition - protocolNameBodyStart
      if (protocolNameByteCount > 65_535) {
        throw EncodeException(fieldPath = "Connect.protocolName", reason = """UTF-8 byte length ${protocolNameByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      buffer.position(protocolNameSizePosition)
      val protocolNamePrefix = protocolNameByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) protocolNamePrefix.toShort() else swapBytes(protocolNamePrefix.toShort()))
      buffer.position(protocolNameEndPosition)
      buffer.writeUByte(value.protocolLevel)
      buffer.writeUByte(value.connectFlags.raw)
      val keepAliveSecondsRaw = value.keepAliveSeconds.toShort()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) keepAliveSecondsRaw else swapBytes(keepAliveSecondsRaw))
      V5PropertyBagCodec.encode(buffer, value.properties, context)
      val clientIdSizePosition = buffer.position()
      repeat(2) { buffer.writeUByte(0u) }
      val clientIdBodyStart = buffer.position()
      buffer.writeText(value.clientId, __textPolicy)
      val clientIdEndPosition = buffer.position()
      val clientIdByteCount = clientIdEndPosition - clientIdBodyStart
      if (clientIdByteCount > 65_535) {
        throw EncodeException(fieldPath = "Connect.clientId", reason = """UTF-8 byte length ${clientIdByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
      }
      buffer.position(clientIdSizePosition)
      val clientIdPrefix = clientIdByteCount.toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) clientIdPrefix.toShort() else swapBytes(clientIdPrefix.toShort()))
      buffer.position(clientIdEndPosition)
      if (value.connectFlags.willPresent) {
        val willPropertiesValue = value.willProperties ?: throw EncodeException(fieldPath = "Connect.willProperties", reason = "@When(\"connectFlags.willPresent\") predicate is true but field is null")
        V5PropertyBagCodec.encode(buffer, willPropertiesValue, context)
      }
      if (value.connectFlags.willPresent) {
        val willTopicValue = value.willTopic ?: throw EncodeException(fieldPath = "Connect.willTopic", reason = "@When(\"connectFlags.willPresent\") predicate is true but field is null")
        val willTopicSizePosition = buffer.position()
        repeat(2) { buffer.writeUByte(0u) }
        val willTopicBodyStart = buffer.position()
        buffer.writeText(willTopicValue, __textPolicy)
        val willTopicEndPosition = buffer.position()
        val willTopicByteCount = willTopicEndPosition - willTopicBodyStart
        if (willTopicByteCount > 65_535) {
          throw EncodeException(fieldPath = "Connect.willTopic", reason = """UTF-8 byte length ${willTopicByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
        }
        buffer.position(willTopicSizePosition)
        val willTopicPrefix = willTopicByteCount.toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) willTopicPrefix.toShort() else swapBytes(willTopicPrefix.toShort()))
        buffer.position(willTopicEndPosition)
      }
      if (value.connectFlags.willPresent) {
        val willPayloadValue = value.willPayload ?: throw EncodeException(fieldPath = "Connect.willPayload", reason = "@When(\"connectFlags.willPresent\") predicate is true but field is null")
        val willPayloadSizePosition = buffer.position()
        repeat(2) { buffer.writeUByte(0u) }
        val willPayloadBodyStart = buffer.position()
        BinaryDataCodec.encode(buffer, willPayloadValue, context)
        val willPayloadEndPosition = buffer.position()
        val willPayloadByteCount = willPayloadEndPosition - willPayloadBodyStart
        if (willPayloadByteCount > 65_535) {
          throw EncodeException(fieldPath = "Connect.willPayload", reason = """encoded payload byte length ${willPayloadByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
        }
        buffer.position(willPayloadSizePosition)
        val willPayloadPrefix = willPayloadByteCount.toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) willPayloadPrefix.toShort() else swapBytes(willPayloadPrefix.toShort()))
        buffer.position(willPayloadEndPosition)
      }
      if (value.connectFlags.usernamePresent) {
        val usernameValue = value.username ?: throw EncodeException(fieldPath = "Connect.username", reason = "@When(\"connectFlags.usernamePresent\") predicate is true but field is null")
        val usernameSizePosition = buffer.position()
        repeat(2) { buffer.writeUByte(0u) }
        val usernameBodyStart = buffer.position()
        buffer.writeText(usernameValue, __textPolicy)
        val usernameEndPosition = buffer.position()
        val usernameByteCount = usernameEndPosition - usernameBodyStart
        if (usernameByteCount > 65_535) {
          throw EncodeException(fieldPath = "Connect.username", reason = """UTF-8 byte length ${usernameByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
        }
        buffer.position(usernameSizePosition)
        val usernamePrefix = usernameByteCount.toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) usernamePrefix.toShort() else swapBytes(usernamePrefix.toShort()))
        buffer.position(usernameEndPosition)
      }
      if (value.connectFlags.passwordPresent) {
        val passwordValue = value.password ?: throw EncodeException(fieldPath = "Connect.password", reason = "@When(\"connectFlags.passwordPresent\") predicate is true but field is null")
        val passwordSizePosition = buffer.position()
        repeat(2) { buffer.writeUByte(0u) }
        val passwordBodyStart = buffer.position()
        BinaryDataCodec.encode(buffer, passwordValue, context)
        val passwordEndPosition = buffer.position()
        val passwordByteCount = passwordEndPosition - passwordBodyStart
        if (passwordByteCount > 65_535) {
          throw EncodeException(fieldPath = "Connect.password", reason = """encoded payload byte length ${passwordByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
        }
        buffer.position(passwordSizePosition)
        val passwordPrefix = passwordByteCount.toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) passwordPrefix.toShort() else swapBytes(passwordPrefix.toShort()))
        buffer.position(passwordEndPosition)
      }
    }
  }

  /**
   * Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the frame is written once, in place.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.Connect,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val __protocolNameContent = __textPolicy.size(value.protocolName)
    if (__protocolNameContent > 65_535) throw LengthPrefixOverflowException("Connect.protocolName", __protocolNameContent, 65_535L)
    val __protocolNameBytes = 2 + __protocolNameContent
    val __propertiesContent = V5PropertyBagCodec.wireSize(value.properties, context).fold(exact = { it }) { return encodeIntoStaged(buffer, value, context) }
    val __propertiesBytes = __propertiesContent
    val __clientIdContent = __textPolicy.size(value.clientId)
    if (__clientIdContent > 65_535) throw LengthPrefixOverflowException("Connect.clientId", __clientIdContent, 65_535L)
    val __clientIdBytes = 2 + __clientIdContent
    val __willPropertiesBytes = if (value.connectFlags.willPresent) {
      val willPropertiesValue = value.willProperties ?: throw WhenFieldMissingException("Connect.willProperties", "connectFlags.willPresent")
      val __willPropertiesContent = V5PropertyBagCodec.wireSize(willPropertiesValue, context).fold(exact = { it }) { return encodeIntoStaged(buffer, value, context) }
      __willPropertiesContent
    } else {
      0
    }
    val __willTopicBytes = if (value.connectFlags.willPresent) {
      val willTopicValue = value.willTopic ?: throw WhenFieldMissingException("Connect.willTopic", "connectFlags.willPresent")
      val __willTopicContent = __textPolicy.size(willTopicValue)
      if (__willTopicContent > 65_535) throw LengthPrefixOverflowException("Connect.willTopic", __willTopicContent, 65_535L)
      2 + __willTopicContent
    } else {
      0
    }
    val __willPayloadBytes = if (value.connectFlags.willPresent) {
      val willPayloadValue = value.willPayload ?: throw WhenFieldMissingException("Connect.willPayload", "connectFlags.willPresent")
      val __willPayloadContent = BinaryDataCodec.wireSize(willPayloadValue, context).fold(exact = { it }) { return encodeIntoStaged(buffer, value, context) }
      if (__willPayloadContent > 65_535) throw LengthPrefixOverflowException("Connect.willPayload", __willPayloadContent, 65_535L)
      2 + __willPayloadContent
    } else {
      0
    }
    val __usernameBytes = if (value.connectFlags.usernamePresent) {
      val usernameValue = value.username ?: throw WhenFieldMissingException("Connect.username", "connectFlags.usernamePresent")
      val __usernameContent = __textPolicy.size(usernameValue)
      if (__usernameContent > 65_535) throw LengthPrefixOverflowException("Connect.username", __usernameContent, 65_535L)
      2 + __usernameContent
    } else {
      0
    }
    val __passwordBytes = if (value.connectFlags.passwordPresent) {
      val passwordValue = value.password ?: throw WhenFieldMissingException("Connect.password", "connectFlags.passwordPresent")
      val __passwordContent = BinaryDataCodec.wireSize(passwordValue, context).fold(exact = { it }) { return encodeIntoStaged(buffer, value, context) }
      if (__passwordContent > 65_535) throw LengthPrefixOverflowException("Connect.password", __passwordContent, 65_535L)
      2 + __passwordContent
    } else {
      0
    }
    val __bodyBytes = 4 + __protocolNameBytes + __propertiesBytes + __clientIdBytes + __willPropertiesBytes + __willTopicBytes + __willPayloadBytes + __usernameBytes + __passwordBytes
    buffer.writeUByte(value.header.raw)
    MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
    val __bodyStart = buffer.position()
    val __protocolNamePrefix = (__protocolNameBytes - 2).toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __protocolNamePrefix.toShort() else swapBytes(__protocolNamePrefix.toShort()))
    buffer.writeText(value.protocolName, __textPolicy)
    buffer.writeUByte(value.protocolLevel)
    buffer.writeUByte(value.connectFlags.raw)
    val keepAliveSecondsRaw = value.keepAliveSeconds.toShort()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) keepAliveSecondsRaw else swapBytes(keepAliveSecondsRaw))
    V5PropertyBagCodec.encode(buffer, value.properties, context)
    val __clientIdPrefix = (__clientIdBytes - 2).toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __clientIdPrefix.toShort() else swapBytes(__clientIdPrefix.toShort()))
    buffer.writeText(value.clientId, __textPolicy)
    if (value.connectFlags.willPresent) {
      val willPropertiesValue = value.willProperties ?: throw WhenFieldMissingException("Connect.willProperties", "connectFlags.willPresent")
      V5PropertyBagCodec.encode(buffer, willPropertiesValue, context)
    }
    if (value.connectFlags.willPresent) {
      val willTopicValue = value.willTopic ?: throw WhenFieldMissingException("Connect.willTopic", "connectFlags.willPresent")
      val __willTopicPrefix = (__willTopicBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __willTopicPrefix.toShort() else swapBytes(__willTopicPrefix.toShort()))
      buffer.writeText(willTopicValue, __textPolicy)
    }
    if (value.connectFlags.willPresent) {
      val willPayloadValue = value.willPayload ?: throw WhenFieldMissingException("Connect.willPayload", "connectFlags.willPresent")
      val __willPayloadPrefix = (__willPayloadBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __willPayloadPrefix.toShort() else swapBytes(__willPayloadPrefix.toShort()))
      BinaryDataCodec.encode(buffer, willPayloadValue, context)
    }
    if (value.connectFlags.usernamePresent) {
      val usernameValue = value.username ?: throw WhenFieldMissingException("Connect.username", "connectFlags.usernamePresent")
      val __usernamePrefix = (__usernameBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __usernamePrefix.toShort() else swapBytes(__usernamePrefix.toShort()))
      buffer.writeText(usernameValue, __textPolicy)
    }
    if (value.connectFlags.passwordPresent) {
      val passwordValue = value.password ?: throw WhenFieldMissingException("Connect.password", "connectFlags.passwordPresent")
      val __passwordPrefix = (__passwordBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __passwordPrefix.toShort() else swapBytes(__passwordPrefix.toShort()))
      BinaryDataCodec.encode(buffer, passwordValue, context)
    }
    val __written = buffer.position() - __bodyStart
    if (__written != __bodyBytes) throw EncodedSizeMismatchException("Connect.@FramedBy", __bodyBytes, __written)
  }

  @Suppress("NAME_SHADOWING")
  private fun encodeIntoStaged(
    buffer: WriteBuffer,
    `value`: MqttV5Packet.Connect,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val __staged = StagedParts.acquire()
    try {
      val __protocolNameContent = __textPolicy.size(value.protocolName)
      if (__protocolNameContent > 65_535) throw LengthPrefixOverflowException("Connect.protocolName", __protocolNameContent, 65_535L)
      val __protocolNameBytes = 2 + __protocolNameContent
      val __propertiesContent = __staged.stage(V5PropertyBagCodec, value.properties, context, buffer.byteOrder)
      val __propertiesBytes = __propertiesContent
      val __clientIdContent = __textPolicy.size(value.clientId)
      if (__clientIdContent > 65_535) throw LengthPrefixOverflowException("Connect.clientId", __clientIdContent, 65_535L)
      val __clientIdBytes = 2 + __clientIdContent
      val __willPropertiesBytes = if (value.connectFlags.willPresent) {
        val willPropertiesValue = value.willProperties ?: throw WhenFieldMissingException("Connect.willProperties", "connectFlags.willPresent")
        val __willPropertiesContent = __staged.stage(V5PropertyBagCodec, willPropertiesValue, context, buffer.byteOrder)
        __willPropertiesContent
      } else {
        0
      }
      val __willTopicBytes = if (value.connectFlags.willPresent) {
        val willTopicValue = value.willTopic ?: throw WhenFieldMissingException("Connect.willTopic", "connectFlags.willPresent")
        val __willTopicContent = __textPolicy.size(willTopicValue)
        if (__willTopicContent > 65_535) throw LengthPrefixOverflowException("Connect.willTopic", __willTopicContent, 65_535L)
        2 + __willTopicContent
      } else {
        0
      }
      val __willPayloadBytes = if (value.connectFlags.willPresent) {
        val willPayloadValue = value.willPayload ?: throw WhenFieldMissingException("Connect.willPayload", "connectFlags.willPresent")
        val __willPayloadContent = __staged.stage(BinaryDataCodec, willPayloadValue, context, buffer.byteOrder)
        if (__willPayloadContent > 65_535) throw LengthPrefixOverflowException("Connect.willPayload", __willPayloadContent, 65_535L)
        2 + __willPayloadContent
      } else {
        0
      }
      val __usernameBytes = if (value.connectFlags.usernamePresent) {
        val usernameValue = value.username ?: throw WhenFieldMissingException("Connect.username", "connectFlags.usernamePresent")
        val __usernameContent = __textPolicy.size(usernameValue)
        if (__usernameContent > 65_535) throw LengthPrefixOverflowException("Connect.username", __usernameContent, 65_535L)
        2 + __usernameContent
      } else {
        0
      }
      val __passwordBytes = if (value.connectFlags.passwordPresent) {
        val passwordValue = value.password ?: throw WhenFieldMissingException("Connect.password", "connectFlags.passwordPresent")
        val __passwordContent = __staged.stage(BinaryDataCodec, passwordValue, context, buffer.byteOrder)
        if (__passwordContent > 65_535) throw LengthPrefixOverflowException("Connect.password", __passwordContent, 65_535L)
        2 + __passwordContent
      } else {
        0
      }
      val __bodyBytes = 4 + __protocolNameBytes + __propertiesBytes + __clientIdBytes + __willPropertiesBytes + __willTopicBytes + __willPayloadBytes + __usernameBytes + __passwordBytes
      buffer.writeUByte(value.header.raw)
      MqttRemainingLengthCodec.encode(buffer, __bodyBytes.toUInt(), context)
      val __bodyStart = buffer.position()
      val __protocolNamePrefix = (__protocolNameBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __protocolNamePrefix.toShort() else swapBytes(__protocolNamePrefix.toShort()))
      buffer.writeText(value.protocolName, __textPolicy)
      buffer.writeUByte(value.protocolLevel)
      buffer.writeUByte(value.connectFlags.raw)
      val keepAliveSecondsRaw = value.keepAliveSeconds.toShort()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) keepAliveSecondsRaw else swapBytes(keepAliveSecondsRaw))
      __staged.writeNext(buffer)
      val __clientIdPrefix = (__clientIdBytes - 2).toUInt()
      buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __clientIdPrefix.toShort() else swapBytes(__clientIdPrefix.toShort()))
      buffer.writeText(value.clientId, __textPolicy)
      if (value.connectFlags.willPresent) {
        val willPropertiesValue = value.willProperties ?: throw WhenFieldMissingException("Connect.willProperties", "connectFlags.willPresent")
        __staged.writeNext(buffer)
      }
      if (value.connectFlags.willPresent) {
        val willTopicValue = value.willTopic ?: throw WhenFieldMissingException("Connect.willTopic", "connectFlags.willPresent")
        val __willTopicPrefix = (__willTopicBytes - 2).toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __willTopicPrefix.toShort() else swapBytes(__willTopicPrefix.toShort()))
        buffer.writeText(willTopicValue, __textPolicy)
      }
      if (value.connectFlags.willPresent) {
        val willPayloadValue = value.willPayload ?: throw WhenFieldMissingException("Connect.willPayload", "connectFlags.willPresent")
        val __willPayloadPrefix = (__willPayloadBytes - 2).toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __willPayloadPrefix.toShort() else swapBytes(__willPayloadPrefix.toShort()))
        __staged.writeNext(buffer)
      }
      if (value.connectFlags.usernamePresent) {
        val usernameValue = value.username ?: throw WhenFieldMissingException("Connect.username", "connectFlags.usernamePresent")
        val __usernamePrefix = (__usernameBytes - 2).toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __usernamePrefix.toShort() else swapBytes(__usernamePrefix.toShort()))
        buffer.writeText(usernameValue, __textPolicy)
      }
      if (value.connectFlags.passwordPresent) {
        val passwordValue = value.password ?: throw WhenFieldMissingException("Connect.password", "connectFlags.passwordPresent")
        val __passwordPrefix = (__passwordBytes - 2).toUInt()
        buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) __passwordPrefix.toShort() else swapBytes(__passwordPrefix.toShort()))
        __staged.writeNext(buffer)
      }
      val __written = buffer.position() - __bodyStart
      if (__written != __bodyBytes) throw EncodedSizeMismatchException("Connect.@FramedBy", __bodyBytes, __written)
    } finally {
      __staged.release()
    }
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
