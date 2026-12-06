@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.gen

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.codec.test.lent.mqtt.ConnectReturnCode
import com.ditchoom.buffer.codec.test.lent.mqtt.DecodeFailure
import com.ditchoom.buffer.codec.test.lent.mqtt.EncodeRefusal
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttCodecInternals
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketType
import com.ditchoom.buffer.codec.test.lent.mqtt.QoS
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionPresent
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionStart
import com.ditchoom.buffer.codec.test.lent.mqtt.SubAckReturnCode
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProblem
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.WireField
import com.ditchoom.buffer.codec.wire.DecodeFailures
import com.ditchoom.buffer.codec.wire.WireContract
import kotlin.jvm.JvmInline

/** The 3.1.1 root's failures: MQTT's, with 3.1.1's reading of a CONNECT flags or SUBSCRIBE QoS byte. */
internal object Mqtt311Failures : DecodeFailures<PacketType, WireField> by MqttFailures {
    override fun invalidValue(
        message: PacketType,
        field: WireField,
        value: Int,
    ): Nothing =
        throw MqttDecodeException(
            when (field) {
                WireField.ConnectFlags -> Connect311Flags.failure(value)
                WireField.SubscriptionOptions ->
                    if (value and 0xFC != 0) {
                        DecodeFailure.ReservedBitSet(field, value)
                    } else {
                        DecodeFailure.InvalidQoS(field)
                    }
                WireField.ProtocolLevel -> DecodeFailure.UnsupportedProtocolLevel(value)
                WireField.ProtocolName -> DecodeFailure.InvalidProtocolName
                else -> DecodeFailure.ReservedBitSet(field, value)
            },
        )
}

/** The protocol level the 3.1.1 root accepts. */
enum class ProtocolLevel311 { V311, }

/** A 3.1.1 CONNECT's flags byte (§3.1.2.3): as 5.0's, and a password needs a user name. */
@JvmInline
value class Connect311Flags private constructor(
    val raw: Int,
) {
    val hasWill: Boolean get() = raw and 0b100 != 0
    val hasUsername: Boolean get() = raw and 0b1000_0000 != 0
    val hasPassword: Boolean get() = raw and 0b0100_0000 != 0
    val sessionStart: SessionStart get() = if (raw and 0b10 != 0) SessionStart.Clean else SessionStart.Resume
    val willQoS: QoS get() = QoS.ofLevel((raw ushr 3) and 0b11)
    val willRetain: Retain get() = if (raw and 0b10_0000 != 0) Retain.Retained else Retain.NotRetained

    override fun toString(): String = "Connect311Flags(0x${raw.toString(16)})"

    companion object {
        internal fun wire(raw: Int): Connect311Flags = Connect311Flags(raw)

        internal fun accepts(raw: Int): Boolean = ConnectFlagsWire.accepts(raw) && (raw and 0b1100_0000 != 0b0100_0000)

        internal fun failure(raw: Int): DecodeFailure =
            if (ConnectFlagsWire.accepts(raw)) DecodeFailure.PasswordWithoutUsername else ConnectFlags.failure(raw)
    }
}

/** A 3.1.1 SUBSCRIBE entry's requested QoS byte (§3.8.3.1): 0 to 2, the other bits reserved. */
@JvmInline
value class RequestedQoS(
    val qos: QoS,
) {
    override fun toString(): String = "RequestedQoS($qos)"
}

@WireContract(ProtocolLevel311::class)
internal object ProtocolLevel311Wire {
    fun fromWire(raw: Int): ProtocolLevel311 = ProtocolLevel311.V311

    fun toWire(value: ProtocolLevel311): Int = 4

    fun accepts(raw: Int): Boolean = raw == 4
}

@WireContract(Connect311Flags::class)
internal object Connect311FlagsWire {
    fun fromWire(raw: Int): Connect311Flags = Connect311Flags.wire(raw)

    fun toWire(value: Connect311Flags): Int = value.raw

    fun accepts(raw: Int): Boolean = Connect311Flags.accepts(raw)
}

@WireContract(RequestedQoS::class)
internal object RequestedQoSWire {
    fun fromWire(raw: Int): RequestedQoS = RequestedQoS(QoS.ofLevel(raw))

    fun toWire(value: RequestedQoS): Int = value.qos.level

    fun accepts(raw: Int): Boolean = raw <= 2
}

@WireContract(ConnectReturnCode::class)
internal object ConnectReturnCodeWire {
    fun fromWire(raw: Int): ConnectReturnCode = ConnectReturnCode.of(raw)

    fun toWire(value: ConnectReturnCode): Int = value.raw
}

@WireContract(SubAckReturnCode::class)
internal object SubAckReturnCodeWire {
    fun fromWire(raw: Int): SubAckReturnCode = SubAckReturnCode.of(raw)

    fun toWire(value: SubAckReturnCode): Int = value.raw
}

internal object Connect311WillTopic {
    fun decode(
        input: ReadBuffer,
        head: Mqtt311ConnectHead,
    ) {
        if (head.flags.hasWill && head.withWillTopic(input, { 1 }, { it.remaining() }) == 0) {
            throw MqttDecodeException(DecodeFailure.InvalidText(WireField.WillTopic, TextProblem.Empty))
        }
    }

    fun encode(willTopic: TextProperty) = ConnectWillTopic.encode(willTopic)
}

internal object ConnAck311SessionPresent {
    fun decode(
        input: ReadBuffer,
        value: Mqtt311ConnAck,
    ) {
        if (value.sessionPresent == SessionPresent.Present && value.returnCode != ConnectReturnCode.Accepted) {
            throw MqttDecodeException(DecodeFailure.SessionPresentOnRefusal)
        }
    }

    fun encode(
        sessionPresent: SessionPresent,
        returnCode: ConnectReturnCode,
    ) {
        if (sessionPresent == SessionPresent.Present && returnCode != ConnectReturnCode.Accepted) {
            MqttEncodeFailures.conditionMismatch(WireField.ConnAckFlags)
        }
    }
}

/** §4.7.3: a 3.1.1 PUBLISH topic is never empty (there is no Topic Alias). */
internal object Publish311TopicPresent {
    fun decode(
        input: ReadBuffer,
        head: Mqtt311PublishHead,
    ) {
        if (head.withTopic(input) { it.remaining() } == 0) {
            throw MqttDecodeException(DecodeFailure.InvalidText(WireField.TopicName, TextProblem.Empty))
        }
    }

    fun encode(topicBytes: Int) {
        if (topicBytes == 0) throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.TopicName, TextProblem.Empty))
    }
}

internal object TopicFilter311Rules {
    fun decode(
        input: ReadBuffer,
        head: Mqtt311TopicFilterHead,
    ) {
        head.withFilter(input) { TopicFilterRules.check(it) }
    }

    fun encode(filter: String) = TopicFilterRules.checkChars(filter)
}

internal object Subscription311Rules {
    fun decode(
        input: ReadBuffer,
        head: Mqtt311SubscriptionHead,
    ) {
        head.withFilter(input) { TopicFilterRules.check(it) }
    }

    fun encode(filter: String) = TopicFilterRules.checkChars(filter)
}
