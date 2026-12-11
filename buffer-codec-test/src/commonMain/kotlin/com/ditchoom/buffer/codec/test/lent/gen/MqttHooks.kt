package com.ditchoom.buffer.codec.test.lent.gen

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.codec.test.lent.mqtt.DecodeFailure
import com.ditchoom.buffer.codec.test.lent.mqtt.EncodeRefusal
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketType
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProblem
import com.ditchoom.buffer.codec.test.lent.mqtt.TopicAlias
import com.ditchoom.buffer.codec.test.lent.mqtt.WireField
import com.ditchoom.buffer.codec.wire.DecodeFailures
import com.ditchoom.buffer.codec.wire.EncodeFailures
import com.ditchoom.buffer.codec.wire.TextFault

/** MQTT's failure taxonomy behind the generated codecs: the same exceptions the hand-written codecs throw. */
internal object MqttFailures : DecodeFailures<PacketType, WireField> {
    override fun reservedType(type: Int): Nothing = fail(DecodeFailure.ReservedPacketType(type))

    override fun invalidFlags(
        message: PacketType,
        flags: Int,
    ): Nothing = fail(DecodeFailure.InvalidFlags(message, flags))

    override fun invalidVarint(field: WireField): Nothing = fail(DecodeFailure.InvalidVariableByteInteger(field))

    override fun tooLarge(
        message: PacketType,
        totalBytes: ByteCount,
        limit: ByteCount,
    ): Nothing = fail(DecodeFailure.TooLarge(message, totalBytes.inWholeBytes, limit.toIntOrThrow()))

    override fun incompleteFrame(
        message: PacketType,
        needed: Int,
        available: Int,
    ): Nothing = fail(DecodeFailure.LengthMismatch(message, WireField.RemainingLength, needed, available))

    override fun lengthMismatch(
        message: PacketType,
        field: WireField,
        declared: Int,
        consumed: Int,
    ): Nothing = fail(DecodeFailure.LengthMismatch(message, field, declared, consumed))

    override fun invalidText(
        field: WireField,
        fault: TextFault,
    ): Nothing = fail(DecodeFailure.InvalidText(field, problemOf(fault)))

    override fun zeroNotAllowed(
        message: PacketType,
        field: WireField,
    ): Nothing = fail(if (field == WireField.PacketIdentifier) DecodeFailure.ZeroPacketId(message) else DecodeFailure.EmptyList(message))

    override fun invalidValue(
        message: PacketType,
        field: WireField,
        value: Int,
    ): Nothing =
        fail(
            when (field) {
                WireField.ProtocolName -> DecodeFailure.InvalidProtocolName
                WireField.ProtocolLevel -> DecodeFailure.UnsupportedProtocolLevel(value)
                WireField.ConnectFlags -> ConnectFlags.failure(value)
                WireField.SubscriptionOptions -> SubscriptionOptionsWire.failure(value)
                else -> DecodeFailure.ReservedBitSet(field, value)
            },
        )

    override fun unknownTag(tag: Int): Nothing = fail(DecodeFailure.UnknownProperty(tag))

    override fun tagNotAllowed(
        message: PacketType,
        tag: Int,
    ): Nothing = fail(DecodeFailure.PropertyNotAllowed(message, tag))

    override fun duplicateTag(tag: Int): Nothing = fail(DecodeFailure.DuplicateProperty(tag))

    override fun invalidTagValue(
        tag: Int,
        value: Long,
    ): Nothing = fail(DecodeFailure.InvalidPropertyValue(tag, value))

    private fun fail(failure: DecodeFailure): Nothing = throw MqttDecodeException(failure)
}

internal object MqttEncodeFailures : EncodeFailures<PacketType, WireField> {
    override fun noRoom(
        needed: Int,
        remaining: Int,
    ): Nothing = refuse(EncodeRefusal.NoRoom(needed, remaining))

    override fun tooLarge(
        message: PacketType,
        remainingLength: Long,
    ): Nothing = refuse(EncodeRefusal.PacketTooLarge(message, remainingLength))

    override fun invalidText(
        field: WireField,
        fault: TextFault,
    ): Nothing = refuse(EncodeRefusal.InvalidText(field, problemOf(fault)))

    override fun textTooLong(
        field: WireField,
        bytes: ByteCount,
    ): Nothing = refuse(EncodeRefusal.TextTooLong(field, bytes.toIntOrThrow()))

    override fun bytesTooLong(
        field: WireField,
        bytes: ByteCount,
    ): Nothing = refuse(EncodeRefusal.BinaryTooLong(field, bytes.toIntOrThrow()))

    override fun zeroNotAllowed(
        message: PacketType,
        field: WireField,
    ): Nothing = refuse(EncodeRefusal.EmptyList(message))

    private fun refuse(refusal: EncodeRefusal): Nothing = throw MqttEncodeException(refusal)
}

private fun problemOf(fault: TextFault): TextProblem =
    fault.fold(
        illFormed = { TextProblem.IllFormed },
        forbidden = { if (it == '\u0000') TextProblem.NullCharacter else TextProblem.WildcardInTopicName },
    )

/** §3.3.2.1: a PUBLISH with an empty topic name needs a Topic Alias. Two fields, so a hook. */
internal object PublishTopicPresent {
    fun decode(
        input: ReadBuffer,
        head: Mqtt5PublishHead,
    ) {
        if (head.topicLength == 0 && head.topicAlias(input) == TopicAlias.None) throw MqttDecodeException(DecodeFailure.TopicNameMissing)
    }

    fun encode(
        topicBytes: Int,
        properties: PublishProperties,
    ) {
        if (topicBytes == 0 && properties.topicAlias == TopicAlias.None) {
            throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.TopicName, TextProblem.Empty))
        }
    }
}
