@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import kotlin.jvm.JvmInline

/** The MQTT version a codec speaks. Its [level] is the CONNECT protocol level byte. */
enum class ProtocolVersion(
    val level: Int,
) {
    V311(4),
    V5(5),
}

/** The control packet types (§2.1.2). The high nibble of the first header byte; 0 is reserved. */
enum class PacketType(
    val nibble: Int,
) {
    Connect(1),
    ConnAck(2),
    Publish(3),
    PubAck(4),
    PubRec(5),
    PubRel(6),
    PubComp(7),
    Subscribe(8),
    SubAck(9),
    Unsubscribe(10),
    UnsubAck(11),
    PingReq(12),
    PingResp(13),
    Disconnect(14),

    /** MQTT 5.0 only; reserved in 3.1.1. */
    Auth(15),
    ;

    /** The low nibble every packet but PUBLISH must carry (§2.1.3). */
    internal val fixedFlags: Int
        get() =
            when (this) {
                PubRel, Subscribe, Unsubscribe -> 0b0010
                else -> 0
            }

    companion object {
        private val byNibble = entries.toTypedArray()

        @MqttCodecInternals
        fun ofNibble(nibble: Int): PacketType = byNibble[nibble - 1]
    }
}

/** Quality of service (§4.3). The value 3 is malformed wherever a QoS is carried. */
enum class QoS(
    val level: Int,
) {
    AtMostOnce(0),
    AtLeastOnce(1),
    ExactlyOnce(2),
    ;

    companion object {
        private val byLevel = entries.toTypedArray()

        /** [level] must be 0, 1 or 2; callers check the wire value first. */
        @MqttCodecInternals
        fun ofLevel(level: Int): QoS = byLevel[level]
    }
}

/** A packet identifier: 1 to 65535 (§2.2.1). Zero is not an identifier. */
@JvmInline
value class PacketId private constructor(
    val value: Int,
) {
    override fun toString(): String = "PacketId($value)"

    companion object {
        /** Throws [PacketIdOutOfRange] unless [value] is 1 to 65535. */
        fun of(value: Int): PacketId {
            if (value !in 1..0xFFFF) throw PacketIdOutOfRange(value)
            return PacketId(value)
        }

        @MqttCodecInternals
        fun unchecked(value: Int): PacketId = PacketId(value)

        // generator contract (@Scalar)
        fun fromWire(raw: Int): PacketId = PacketId(raw)

        fun toWire(value: PacketId): Int = value.value
    }
}

/** Thrown by [PacketId.of] for a value outside 1 to 65535. */
class PacketIdOutOfRange(
    val value: Int,
) : IllegalArgumentException() {
    override val message: String
        get() = "a packet identifier is 1..65535, not $value"
}

/**
 * How a PUBLISH is delivered: its QoS, its packet identifier (QoS 1 and 2 only) and its DUP flag
 * (a redelivery; QoS 1 and 2 only). One `Int`; a QoS 0 publish with an identifier or a DUP flag
 * cannot be built.
 */
@JvmInline
value class Delivery private constructor(
    // bits 0-15 packet id, 16-17 qos, 18 dup
    private val bits: Int,
) {
    val qos: QoS get() = QoS.ofLevel((bits ushr 16) and 0b11)

    /** True for a redelivery (DUP). Always false for QoS 0. */
    val duplicate: Boolean get() = bits and DUP != 0

    /** [atMostOnce] for QoS 0, else [acknowledged] with the identifier and the QoS. */
    inline fun <R> fold(
        atMostOnce: () -> R,
        acknowledged: (id: PacketId, qos: QoS) -> R,
    ): R = if (qosLevel == 0) atMostOnce() else acknowledged(packetIdUnchecked, qos)

    @PublishedApi internal val qosLevel: Int get() = (bits ushr 16) and 0b11

    @PublishedApi internal val packetIdUnchecked: PacketId get() = PacketId.unchecked(bits and 0xFFFF)

    /** The same delivery marked as a redelivery. QoS 0 is never redelivered and is returned unchanged. */
    fun redelivered(): Delivery = if (qosLevel == 0) this else Delivery(bits or DUP)

    /** The PUBLISH header flags this delivery contributes: DUP (bit 3) and QoS (bits 1-2). */
    @MqttCodecInternals
    fun headerFlags(): Int = (if (duplicate) 0b1000 else 0) or (qosLevel shl 1)

    override fun toString(): String =
        fold({ "Delivery.AtMostOnce" }, { id, qos -> "Delivery($qos, ${id.value}${if (duplicate) ", dup" else ""})" })

    companion object {
        private const val DUP = 1 shl 18

        val AtMostOnce: Delivery = Delivery(0)

        fun atLeastOnce(id: PacketId): Delivery = Delivery((1 shl 16) or id.value)

        fun exactlyOnce(id: PacketId): Delivery = Delivery((2 shl 16) or id.value)

        /** From a PUBLISH first byte's low nibble and its identifier (0 for QoS 0). */
        fun fromWire(
            flags: Int,
            id: Int,
        ): Delivery = Delivery((((flags ushr 1) and 0b11) shl 16) or (if (flags and 0b1000 != 0) DUP else 0) or id)

        // generator contract (@FlagBits carrier): bits are the first byte's low nibble, in place
        fun toWire(value: Delivery): Int = value.headerFlags()

        fun accepts(bits: Int): Boolean {
            val qos = (bits ushr 1) and 0b11
            return qos != 3 && !(qos == 0 && bits and 0b1000 != 0)
        }

        fun carries(bits: Int): Boolean = bits and 0b0110 != 0

        fun carried(value: Delivery): Int = value.packetIdUnchecked.value
    }
}

/** The RETAIN flag of a PUBLISH (§3.3.1.3). */
enum class Retain {
    Retained,
    NotRetained,
    ;

    // generator contract (@FlagBits)
    companion object {
        fun fromWire(bits: Int): Retain = if (bits != 0) Retained else NotRetained

        fun toWire(value: Retain): Int = if (value == Retained) 1 else 0
    }
}

/** The Session Present flag of a CONNACK (§3.2.2.2). */
enum class SessionPresent { Present, Absent }

/** Keep alive in seconds (§3.1.2.10). Zero turns the mechanism off. */
@JvmInline
value class KeepAlive private constructor(
    val seconds: Int,
) {
    override fun toString(): String = "KeepAlive(${seconds}s)"

    companion object {
        val Off: KeepAlive = KeepAlive(0)

        /** Throws [ValueOutOfRange] unless [seconds] is 0 to 65535. */
        fun seconds(seconds: Int): KeepAlive {
            if (seconds !in 0..0xFFFF) throw ValueOutOfRange(ValueOutOfRange.Field.KeepAlive, seconds.toLong())
            return KeepAlive(seconds)
        }

        @MqttCodecInternals
        fun unchecked(seconds: Int): KeepAlive = KeepAlive(seconds)
    }
}

/** Thrown when a value given to a builder is outside the range its wire field can carry. */
class ValueOutOfRange(
    val field: Field,
    val value: Long,
) : IllegalArgumentException() {
    enum class Field {
        KeepAlive,
        ReceiveMaximum,
        MaximumPacketSize,
        TopicAlias,
        TopicAliasMaximum,
        SubscriptionIdentifier,
        Interval,
    }

    override val message: String
        get() = "${this.field} cannot carry $value"
}

/** Whether the server discards or resumes session state: 3.1.1 Clean Session, 5.0 Clean Start. */
enum class SessionStart { Clean, Resume }
