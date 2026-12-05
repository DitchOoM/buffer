@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.gen

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.DisconnectReason
import com.ditchoom.buffer.codec.test.lent.mqtt.Interval
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttCodecInternals
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.PayloadFormat
import com.ditchoom.buffer.codec.test.lent.mqtt.PubAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.ReasonCode
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.SubscriptionIdentifiers
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.TopicAlias
import com.ditchoom.buffer.codec.test.lent.mqtt.UserProperties
import com.ditchoom.buffer.codec.wire.WireContract

/*
 * The wire contracts of the MQTT value types the schemas carry. Internal: the unchecked conversions
 * the codecs need stay out of the types' public API. Each reaches its type only as the hand-written
 * codecs do: mqtt-core's types through their `@MqttCodecInternals` entry points (another module in
 * mqtt), mqtt-v5's through their module-internal `wire` / `of` functions.
 */

/** Decode refuses 0 before this runs (`@NonZero`). */
@WireContract(PacketId::class)
internal object PacketIdWire {
    fun fromWire(raw: Int): PacketId = PacketId.unchecked(raw)

    fun toWire(value: PacketId): Int = value.value
}

/** The PUBLISH DUP and QoS bits (1-3 of the first byte), carrying the packet identifier for QoS 1 and 2. */
@WireContract(Delivery::class)
internal object DeliveryWire {
    fun fromWire(
        bits: Int,
        carried: Int,
    ): Delivery = Delivery.fromWire(bits, carried)

    fun toWire(value: Delivery): Int = value.headerFlags()

    /** QoS 3 is malformed; so is DUP on QoS 0 (§3.3.1.1). */
    fun accepts(bits: Int): Boolean {
        val qos = (bits ushr 1) and 0b11
        return qos != 3 && !(qos == 0 && bits and 0b1000 != 0)
    }

    fun carries(bits: Int): Boolean = bits and 0b0110 != 0

    fun carried(value: Delivery): Int = value.fold({ 0 }, { id, _ -> id.value })
}

@WireContract(Retain::class)
internal object RetainWire {
    fun fromWire(bits: Int): Retain = if (bits != 0) Retain.Retained else Retain.NotRetained

    fun toWire(value: Retain): Int = if (value == Retain.Retained) 1 else 0
}

@WireContract(PubAckReason::class)
internal object PubAckReasonWire {
    val Default: PubAckReason get() = ReasonCode.Success

    fun fromWire(raw: Int): PubAckReason = PubAckReason.of(raw)

    fun toWire(value: PubAckReason): Int = value.raw
}

@WireContract(DisconnectReason::class)
internal object DisconnectReasonWire {
    val Default: DisconnectReason get() = ReasonCode.NormalDisconnection

    fun fromWire(raw: Int): DisconnectReason = DisconnectReason.of(raw)

    fun toWire(value: DisconnectReason): Int = value.raw
}

@WireContract(TextProperty::class)
internal object TextPropertyWire {
    val Absent: TextProperty get() = TextProperty.Absent

    fun fromWire(text: String): TextProperty = TextProperty.Present(text)

    inline fun <R> fold(
        value: TextProperty,
        absent: () -> R,
        present: (String) -> R,
    ): R = if (value is TextProperty.Present) present(value.text) else absent()
}

@WireContract(BinaryProperty::class)
internal object BinaryPropertyWire {
    val Absent: BinaryProperty get() = BinaryProperty.Absent

    fun fromWire(bytes: ReadBuffer): BinaryProperty = BinaryProperty.Present(bytes)

    inline fun <R> fold(
        value: BinaryProperty,
        absent: () -> R,
        present: (ReadBuffer) -> R,
    ): R = if (value is BinaryProperty.Present) present(value.bytes) else absent()
}

@WireContract(Interval::class)
internal object IntervalWire {
    val Absent: Interval get() = Interval.Absent

    fun fromWire(raw: Long): Interval = Interval.wire(raw)

    inline fun <R> fold(
        value: Interval,
        absent: () -> R,
        present: (Long) -> R,
    ): R = value.fold(absent, present)
}

/** Decode refuses 0 before this runs (`@NonZero`). */
@WireContract(TopicAlias::class)
internal object TopicAliasWire {
    val Absent: TopicAlias get() = TopicAlias.None

    fun fromWire(raw: Int): TopicAlias = TopicAlias.wire(raw)

    inline fun <R> fold(
        value: TopicAlias,
        absent: () -> R,
        present: (Int) -> R,
    ): R = value.fold(absent, present)
}

@WireContract(PayloadFormat::class)
internal object PayloadFormatWire {
    val Absent: PayloadFormat get() = PayloadFormat.Unspecified

    fun fromWire(raw: Int): PayloadFormat = if (raw == 1) PayloadFormat.Utf8 else PayloadFormat.Unspecified

    fun accepts(raw: Int): Boolean = raw <= 1

    inline fun <R> fold(
        value: PayloadFormat,
        absent: () -> R,
        present: (Int) -> R,
    ): R = if (value == PayloadFormat.Utf8) present(1) else absent()
}

@WireContract(UserProperties::class)
internal object UserPropertiesWire {
    val Empty: UserProperties get() = UserProperties.Empty

    fun fromWire(
        names: List<String>,
        values: List<String>,
    ): UserProperties = UserProperties.of(names, values)
}

@WireContract(SubscriptionIdentifiers::class)
internal object SubscriptionIdentifiersWire {
    val Empty: SubscriptionIdentifiers get() = SubscriptionIdentifiers.Empty

    fun fromWire(values: IntArray): SubscriptionIdentifiers = SubscriptionIdentifiers.of(values)
}
