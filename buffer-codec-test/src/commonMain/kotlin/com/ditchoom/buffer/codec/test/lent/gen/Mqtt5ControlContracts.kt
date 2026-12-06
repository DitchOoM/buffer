@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.gen

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.codec.test.lent.mqtt.AuthReason
import com.ditchoom.buffer.codec.test.lent.mqtt.Availability
import com.ditchoom.buffer.codec.test.lent.mqtt.ConnAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.DecodeFailure
import com.ditchoom.buffer.codec.test.lent.mqtt.EncodeRefusal
import com.ditchoom.buffer.codec.test.lent.mqtt.KeepAlive
import com.ditchoom.buffer.codec.test.lent.mqtt.LocalDelivery
import com.ditchoom.buffer.codec.test.lent.mqtt.MaximumPacketSize
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttCodecInternals
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.ProblemInformationRequest
import com.ditchoom.buffer.codec.test.lent.mqtt.PubRelReason
import com.ditchoom.buffer.codec.test.lent.mqtt.QoS
import com.ditchoom.buffer.codec.test.lent.mqtt.ReasonCode
import com.ditchoom.buffer.codec.test.lent.mqtt.ReceiveMaximum
import com.ditchoom.buffer.codec.test.lent.mqtt.ResponseInformationRequest
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.ServerKeepAlive
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionPresent
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionStart
import com.ditchoom.buffer.codec.test.lent.mqtt.SubAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.SubscriptionIdentifier
import com.ditchoom.buffer.codec.test.lent.mqtt.SubscriptionOptions
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProblem
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.UnsubAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.WireField
import com.ditchoom.buffer.codec.wire.WireContract
import kotlin.jvm.JvmInline

/*
 * The fixture's own CONNECT value types (the hand-written codec keeps these as bare bytes and
 * flags), the wire contracts of the 5.0 control packets' values, and their cross-field hooks.
 */

/** The protocol name's length prefix: always 4. */
enum class ProtocolNameLength { Four, }

/** The protocol name: always "MQTT". */
enum class ProtocolName { Mqtt, }

/** The protocol level this root accepts. */
enum class ProtocolLevel { V5, }

/** CONNECT's flags byte (§3.1.2.3). Decode has refused the reserved bit, QoS 3 and Will bits without a Will. */
@JvmInline
value class ConnectFlags private constructor(
    val raw: Int,
) {
    val hasWill: Boolean get() = raw and WILL != 0
    val hasUsername: Boolean get() = raw and USERNAME != 0
    val hasPassword: Boolean get() = raw and PASSWORD != 0
    val sessionStart: SessionStart get() = if (raw and CLEAN != 0) SessionStart.Clean else SessionStart.Resume
    val willQoS: QoS get() = QoS.ofLevel((raw ushr 3) and 0b11)
    val willRetain: Retain get() = if (raw and RETAIN != 0) Retain.Retained else Retain.NotRetained

    override fun toString(): String = "ConnectFlags(0x${raw.toString(16)})"

    companion object {
        private const val CLEAN = 0b10
        private const val WILL = 0b100
        private const val RETAIN = 0b10_0000
        private const val PASSWORD = 0b0100_0000
        private const val USERNAME = 0b1000_0000

        fun of(
            sessionStart: SessionStart,
            will: Pair<QoS, Retain>?,
            username: Boolean,
            password: Boolean,
        ): ConnectFlags {
            var f = if (sessionStart == SessionStart.Clean) CLEAN else 0
            if (will != null) f = f or WILL or (will.first.level shl 3) or (if (will.second == Retain.Retained) RETAIN else 0)
            if (username) f = f or USERNAME
            if (password) f = f or PASSWORD
            return ConnectFlags(f)
        }

        internal fun wire(raw: Int): ConnectFlags = ConnectFlags(raw)

        /** The oracle's order: the reserved bit, then QoS 3, then Will bits without a Will. */
        internal fun failure(raw: Int): DecodeFailure =
            when {
                raw and 1 != 0 -> DecodeFailure.ReservedBitSet(WireField.ConnectFlags, raw)
                (raw ushr 3) and 0b11 == 3 -> DecodeFailure.InvalidQoS(WireField.WillQoS)
                else -> DecodeFailure.WillFlagsWithoutWill
            }
    }
}

/** CONNACK's Topic Alias Maximum (§3.2.2.3.8) and CONNECT's (§3.1.2.11.5): 0, the default, accepts none. */
@JvmInline
value class TopicAliasMaximum(
    val value: Int,
) {
    override fun toString(): String = "TopicAliasMaximum($value)"
}

@WireContract(ProtocolNameLength::class)
internal object ProtocolNameLengthWire {
    fun fromWire(raw: Int): ProtocolNameLength = ProtocolNameLength.Four

    fun toWire(value: ProtocolNameLength): Int = 4

    fun accepts(raw: Int): Boolean = raw == 4
}

@WireContract(ProtocolName::class)
internal object ProtocolNameWire {
    private const val MQTT = 0x4D51_5454

    fun fromWire(raw: Int): ProtocolName = ProtocolName.Mqtt

    fun toWire(value: ProtocolName): Int = MQTT

    fun accepts(raw: Int): Boolean = raw == MQTT
}

@WireContract(ProtocolLevel::class)
internal object ProtocolLevelWire {
    fun fromWire(raw: Int): ProtocolLevel = ProtocolLevel.V5

    fun toWire(value: ProtocolLevel): Int = 5

    fun accepts(raw: Int): Boolean = raw == 5
}

@WireContract(ConnectFlags::class)
internal object ConnectFlagsWire {
    fun fromWire(raw: Int): ConnectFlags = ConnectFlags.wire(raw)

    fun toWire(value: ConnectFlags): Int = value.raw

    fun accepts(raw: Int): Boolean {
        val qos = (raw ushr 3) and 0b11
        return raw and 1 == 0 && qos != 3 && (raw and 0b100 != 0 || (qos == 0 && raw and 0b10_0000 == 0))
    }
}

@WireContract(KeepAlive::class)
internal object KeepAliveWire {
    fun fromWire(raw: Int): KeepAlive = KeepAlive.unchecked(raw)

    fun toWire(value: KeepAlive): Int = value.seconds
}

@WireContract(SessionPresent::class)
internal object SessionPresentWire {
    fun fromWire(raw: Int): SessionPresent = if (raw != 0) SessionPresent.Present else SessionPresent.Absent

    fun toWire(value: SessionPresent): Int = if (value == SessionPresent.Present) 1 else 0

    /** Bits 7-1 are reserved (§3.2.2.1). */
    fun accepts(raw: Int): Boolean = raw and 0xFE == 0
}

@WireContract(ConnAckReason::class)
internal object ConnAckReasonWire {
    fun fromWire(raw: Int): ConnAckReason = ConnAckReason.of(raw)

    fun toWire(value: ConnAckReason): Int = value.raw
}

@WireContract(PubRelReason::class)
internal object PubRelReasonWire {
    val Default: PubRelReason get() = ReasonCode.Success

    fun fromWire(raw: Int): PubRelReason = PubRelReason.of(raw)

    fun toWire(value: PubRelReason): Int = value.raw
}

@WireContract(SubAckReason::class)
internal object SubAckReasonWire {
    fun fromWire(raw: Int): SubAckReason = SubAckReason.of(raw)

    fun toWire(value: SubAckReason): Int = value.raw
}

@WireContract(UnsubAckReason::class)
internal object UnsubAckReasonWire {
    fun fromWire(raw: Int): UnsubAckReason = UnsubAckReason.of(raw)

    fun toWire(value: UnsubAckReason): Int = value.raw
}

@WireContract(AuthReason::class)
internal object AuthReasonWire {
    val Default: AuthReason get() = ReasonCode.Success

    fun fromWire(raw: Int): AuthReason = AuthReason.of(raw)

    fun toWire(value: AuthReason): Int = value.raw
}

@WireContract(SubscriptionOptions::class)
internal object SubscriptionOptionsWire {
    fun fromWire(raw: Int): SubscriptionOptions = SubscriptionOptions.wire(raw)

    fun toWire(value: SubscriptionOptions): Int = value.raw

    /** The reserved bits, QoS 3 and Retain Handling 3 are malformed (§3.8.3.1). */
    fun accepts(raw: Int): Boolean = raw and 0b1100_0000 == 0 && raw and 0b11 != 3 && (raw ushr 4) and 0b11 != 3

    internal fun failure(raw: Int): DecodeFailure =
        when {
            raw and 0b1100_0000 != 0 -> DecodeFailure.ReservedBitSet(WireField.SubscriptionOptions, raw)
            raw and 0b11 == 3 -> DecodeFailure.InvalidQoS(WireField.SubscriptionOptions)
            else -> DecodeFailure.InvalidRetainHandling
        }
}

@WireContract(ReceiveMaximum::class)
internal object ReceiveMaximumWire {
    val Absent: ReceiveMaximum get() = ReceiveMaximum.Default

    fun fromWire(raw: Int): ReceiveMaximum = ReceiveMaximum.wire(raw)

    inline fun <R> fold(
        value: ReceiveMaximum,
        absent: () -> R,
        present: (Int) -> R,
    ): R = if (value.value == 0xFFFF) absent() else present(value.value)
}

@WireContract(MaximumPacketSize::class)
internal object MaximumPacketSizeWire {
    val Absent: MaximumPacketSize get() = MaximumPacketSize.Unlimited

    fun fromWire(raw: Long): MaximumPacketSize = MaximumPacketSize.wire(raw)

    inline fun <R> fold(
        value: MaximumPacketSize,
        absent: () -> R,
        present: (Long) -> R,
    ): R = value.fold(absent, present)
}

@WireContract(TopicAliasMaximum::class)
internal object TopicAliasMaximumWire {
    val Absent: TopicAliasMaximum get() = TopicAliasMaximum(0)

    fun fromWire(raw: Int): TopicAliasMaximum = TopicAliasMaximum(raw)

    inline fun <R> fold(
        value: TopicAliasMaximum,
        absent: () -> R,
        present: (Int) -> R,
    ): R = if (value.value == 0) absent() else present(value.value)
}

@WireContract(ResponseInformationRequest::class)
internal object ResponseInformationRequestWire {
    val Absent: ResponseInformationRequest get() = ResponseInformationRequest.NotRequested

    fun fromWire(raw: Int): ResponseInformationRequest =
        if (raw == 1) ResponseInformationRequest.Requested else ResponseInformationRequest.NotRequested

    fun accepts(raw: Int): Boolean = raw <= 1

    inline fun <R> fold(
        value: ResponseInformationRequest,
        absent: () -> R,
        present: (Int) -> R,
    ): R = if (value == ResponseInformationRequest.Requested) present(1) else absent()
}

@WireContract(ProblemInformationRequest::class)
internal object ProblemInformationRequestWire {
    val Absent: ProblemInformationRequest get() = ProblemInformationRequest.Requested

    fun fromWire(raw: Int): ProblemInformationRequest =
        if (raw == 0) ProblemInformationRequest.NotRequested else ProblemInformationRequest.Requested

    fun accepts(raw: Int): Boolean = raw <= 1

    inline fun <R> fold(
        value: ProblemInformationRequest,
        absent: () -> R,
        present: (Int) -> R,
    ): R = if (value == ProblemInformationRequest.NotRequested) present(0) else absent()
}

/** CONNACK's Maximum QoS (§3.2.2.3.4): absent means 2; only 0 and 1 may be sent. */
@WireContract(QoS::class)
internal object MaximumQoSWire {
    val Absent: QoS get() = QoS.ExactlyOnce

    fun fromWire(raw: Int): QoS = QoS.ofLevel(raw)

    fun accepts(raw: Int): Boolean = raw <= 1

    inline fun <R> fold(
        value: QoS,
        absent: () -> R,
        present: (Int) -> R,
    ): R = if (value == QoS.ExactlyOnce) absent() else present(value.level)
}

@WireContract(Availability::class)
internal object AvailabilityWire {
    val Absent: Availability get() = Availability.Available

    fun fromWire(raw: Int): Availability = if (raw == 0) Availability.NotAvailable else Availability.Available

    fun accepts(raw: Int): Boolean = raw <= 1

    inline fun <R> fold(
        value: Availability,
        absent: () -> R,
        present: (Int) -> R,
    ): R = if (value == Availability.NotAvailable) present(0) else absent()
}

@WireContract(ServerKeepAlive::class)
internal object ServerKeepAliveWire {
    val Absent: ServerKeepAlive get() = ServerKeepAlive.Absent

    fun fromWire(raw: Int): ServerKeepAlive = ServerKeepAlive.of(KeepAlive.unchecked(raw))

    inline fun <R> fold(
        value: ServerKeepAlive,
        absent: () -> R,
        present: (Int) -> R,
    ): R = value.fold(absent) { present(it.seconds) }
}

@WireContract(SubscriptionIdentifier::class)
internal object SubscriptionIdentifierWire {
    val Absent: SubscriptionIdentifier get() = SubscriptionIdentifier.None

    fun fromWire(raw: Int): SubscriptionIdentifier = SubscriptionIdentifier.wire(raw)

    inline fun <R> fold(
        value: SubscriptionIdentifier,
        absent: () -> R,
        present: (Int) -> R,
    ): R = value.fold(absent, present)
}

/** §3.1.3.3: a Will Topic is a topic name, so it is not empty. */
internal object ConnectWillTopic {
    fun decode(
        input: ReadBuffer,
        head: Mqtt5ConnectHead,
    ) {
        if (head.flags.hasWill && head.withWillTopic(input, { 1 }, { it.remaining() }) == 0) {
            throw MqttDecodeException(DecodeFailure.InvalidText(WireField.WillTopic, TextProblem.Empty))
        }
    }

    fun encode(willTopic: TextProperty) {
        if (willTopic is TextProperty.Present && willTopic.text.isEmpty()) {
            throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.WillTopic, TextProblem.Empty))
        }
    }
}

/** §3.2.2.1.1: a refused connection has no session. */
internal object ConnAckSessionPresent {
    fun decode(
        input: ReadBuffer,
        value: Mqtt5ConnAck,
    ) {
        if (value.sessionPresent == SessionPresent.Present && value.reason != ReasonCode.Success) {
            throw MqttDecodeException(DecodeFailure.SessionPresentOnRefusal)
        }
    }

    fun encode(
        sessionPresent: SessionPresent,
        reason: ConnAckReason,
    ) {
        if (sessionPresent == SessionPresent.Present &&
            reason != ReasonCode.Success
        ) {
            MqttEncodeFailures.conditionMismatch(WireField.ConnAckFlags)
        }
    }
}

/** §3.1.2.11.10, §3.2.2.3.18, §3.15.2.2.3: Authentication Data needs a Method. */
internal object AuthenticationDataNeedsMethod {
    private const val METHOD = 1L shl 0x15
    private const val DATA = 1L shl 0x16

    fun decode(present: Long) {
        if (present and DATA != 0L && present and METHOD == 0L) throw MqttDecodeException(DecodeFailure.AuthenticationDataWithoutMethod)
    }

    fun encode(block: ConnectProperties) = encode(block.authenticationMethod, block.authenticationData)

    fun encode(block: ConnAckProperties) = encode(block.authenticationMethod, block.authenticationData)

    fun encode(block: AuthProperties) = encode(block.authenticationMethod, block.authenticationData)

    private fun encode(
        method: TextProperty,
        data: com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty,
    ) {
        if (method !is TextProperty.Present && data !is com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty.Absent) {
            throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.AuthenticationMethod, TextProblem.Empty))
        }
    }
}

/** A topic filter (§4.7): not empty; `+` and `#` fill a whole level, and `#` is the last. */
internal object TopicFilterRules {
    fun decode(
        input: ReadBuffer,
        head: Mqtt5TopicFilterHead,
    ) {
        head.withFilter(input) { check(it) }
    }

    fun encode(filter: String) = checkChars(filter)

    fun check(text: ReadBuffer) {
        val start = text.position()
        val end = text.limit()
        if (start == end) throw MqttDecodeException(DecodeFailure.InvalidText(WireField.TopicFilter, TextProblem.Empty))
        for (j in start until end) {
            val c = text[j].toInt()
            if (c == PLUS || c == HASH) {
                val levelStart = j == start || text[j - 1].toInt() == SLASH
                val levelEnd = j == end - 1 || text[j + 1].toInt() == SLASH
                if (!levelStart || !levelEnd || (c == HASH && j != end - 1)) {
                    throw MqttDecodeException(DecodeFailure.InvalidText(WireField.TopicFilter, TextProblem.MisplacedWildcard))
                }
            }
        }
    }

    fun checkChars(text: String) {
        val end = text.length
        if (end == 0) throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.TopicFilter, TextProblem.Empty))
        for (j in 0 until end) {
            val c = text[j].code
            if (c == PLUS || c == HASH) {
                val levelStart = j == 0 || text[j - 1].code == SLASH
                val levelEnd = j == end - 1 || text[j + 1].code == SLASH
                if (!levelStart || !levelEnd || (c == HASH && j != end - 1)) {
                    throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.TopicFilter, TextProblem.MisplacedWildcard))
                }
            }
        }
    }

    private const val PLUS = '+'.code
    private const val HASH = '#'.code
    private const val SLASH = '/'.code
}

/**
 * A SUBSCRIBE entry: a valid filter, and No Local only off shared subscriptions (§3.8.3.1). Runs
 * before the options byte's own checks, in the hand-written codec's order.
 */
internal object SubscriptionRules {
    fun decode(
        input: ReadBuffer,
        head: Mqtt5SubscriptionHead,
    ) {
        val shared =
            head.withFilter(input) {
                TopicFilterRules.check(it)
                isShared(it)
            }
        val options = head.options(input)
        // an invalid options byte is the options' own failure, reported after this
        if (shared && SubscriptionOptionsWire.accepts(options.raw) && options.localDelivery == LocalDelivery.NoLocal) {
            throw MqttDecodeException(DecodeFailure.NoLocalOnSharedSubscription)
        }
    }

    fun encode(
        filter: String,
        options: SubscriptionOptions,
    ) {
        TopicFilterRules.checkChars(filter)
        if (options.localDelivery == LocalDelivery.NoLocal && filter.startsWith(SHARE)) {
            throw MqttEncodeException(EncodeRefusal.NoLocalOnSharedSubscription)
        }
    }

    private const val SHARE = "\$share/"

    private fun isShared(text: ReadBuffer): Boolean {
        val start = text.position()
        if (text.limit() - start < SHARE.length) return false
        for (k in SHARE.indices) if (text[start + k].toInt() != SHARE[k].code) return false
        return true
    }
}
