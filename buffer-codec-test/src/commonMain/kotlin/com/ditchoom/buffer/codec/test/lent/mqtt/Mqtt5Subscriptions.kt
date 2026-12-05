@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import kotlin.jvm.JvmInline

/** No Local (§3.8.3.1): whether our own publishes come back on this subscription. */
enum class LocalDelivery { Deliver, NoLocal }

/** Retain As Published (§3.8.3.1): whether forwarded messages keep their RETAIN flag. */
enum class RetainAsPublished { Cleared, Kept }

/** Retain Handling (§3.8.3.1): when retained messages are sent for a new subscription. */
enum class RetainHandling { SendOnSubscribe, SendIfNewSubscription, DoNotSend }

/** The options byte of one subscription. One `Int`; reserved bits cannot be set. */
@JvmInline
value class SubscriptionOptions private constructor(
    val raw: Int,
) {
    val maximumQoS: QoS get() = QoS.ofLevel(raw and 0b11)
    val localDelivery: LocalDelivery get() = if (raw and 0b100 != 0) LocalDelivery.NoLocal else LocalDelivery.Deliver
    val retainAsPublished: RetainAsPublished get() = if (raw and 0b1000 != 0) RetainAsPublished.Kept else RetainAsPublished.Cleared
    val retainHandling: RetainHandling get() = RetainHandling.entries[(raw ushr 4) and 0b11]

    fun withMaximumQoS(v: QoS) = SubscriptionOptions((raw and 0b11.inv()) or v.level)

    fun withLocalDelivery(v: LocalDelivery) = SubscriptionOptions((raw and 0b100.inv()) or (if (v == LocalDelivery.NoLocal) 0b100 else 0))

    fun withRetainAsPublished(v: RetainAsPublished) =
        SubscriptionOptions((raw and 0b1000.inv()) or (if (v == RetainAsPublished.Kept) 0b1000 else 0))

    fun withRetainHandling(v: RetainHandling) = SubscriptionOptions((raw and 0b11_0000.inv()) or (v.ordinal shl 4))

    override fun toString(): String = "SubscriptionOptions($maximumQoS, $localDelivery, $retainAsPublished, $retainHandling)"

    companion object {
        /** [qos], local delivery, RETAIN cleared, retained messages sent on subscribe: the spec's zero bits. */
        fun of(qos: QoS): SubscriptionOptions = SubscriptionOptions(qos.level)

        internal fun wire(raw: Int): SubscriptionOptions = SubscriptionOptions(raw)
    }
}

/** One topic filter of a 5.0 SUBSCRIBE and its options. */
class Mqtt5Subscription(
    val filter: String,
    val options: SubscriptionOptions,
) {
    override fun toString(): String = "Mqtt5Subscription($filter, $options)"
}

private fun isShared(filter: String): Boolean = filter.startsWith("\$share/")

/** A 5.0 SUBSCRIBE (§3.8): an identifier, properties and at least one subscription. */
class Mqtt5Subscribe private constructor(
    val packetId: PacketId,
    val subscriptions: List<Mqtt5Subscription>,
    val properties: SubscribeProperties,
) {
    constructor(packetId: PacketId, subscriptions: List<Mqtt5Subscription>) : this(packetId, subscriptions, SubscribeProperties.None)

    fun withProperties(v: SubscribeProperties) = Mqtt5Subscribe(packetId, subscriptions, v)

    /** @throws MqttEncodeException */
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Subscribe, sizes().last().toLong())

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val sizes = sizes()
        val remaining = sizes.last()
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.Subscribe, remaining.toLong()))
        MqttFrames.writeHeader(out, 0x82, remaining)
        out.writeShort(packetId.value.toShort())
        PropertyWriter.write(out, sizes[subscriptions.size]) { properties.write(this) }
        for (i in subscriptions.indices) {
            MqttText.write(out, subscriptions[i].filter, sizes[i])
            out.writeByte(subscriptions[i].options.raw.toByte())
        }
    }

    /** UTF-8 size per filter, the property content, then the remaining length. */
    private fun sizes(): IntArray {
        if (subscriptions.isEmpty()) throw MqttEncodeException(EncodeRefusal.EmptyList(PacketType.Subscribe))
        val n = subscriptions.size
        val sizes = IntArray(n + 2)
        val content = PropertyWriter.size { properties.write(this) }
        sizes[n] = content
        var remaining = 2L + PropertyWriter.blockBytes(content)
        for (i in 0 until n) {
            val s = subscriptions[i]
            sizes[i] = MqttText.size(s.filter, WireField.TopicFilter, TextKind.TopicFilter)
            if (s.options.localDelivery == LocalDelivery.NoLocal && isShared(s.filter)) {
                throw MqttEncodeException(EncodeRefusal.NoLocalOnSharedSubscription)
            }
            remaining += 3 + sizes[i]
        }
        MqttFrames.totalBytes(PacketType.Subscribe, remaining)
        sizes[n + 1] = remaining.toInt()
        return sizes
    }

    override fun toString(): String = "Mqtt5Subscribe(${packetId.value}, $subscriptions, $properties)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5Subscribe {
            val r = body(input, frame, PacketType.Subscribe)
            val id = packetIdOf(r)
            val sink = SubscribeProperties.Sink()
            skipTo(r, PropertyReader.read(input, r.end - frame.remainingLength, r.at, r.end, Host.Subscribe, sink))
            val list = ArrayList<Mqtt5Subscription>()
            while (r.left > 0) {
                val filter = r.text(WireField.TopicFilter, TextKind.TopicFilter)
                val options = r.byte(WireField.SubscriptionOptions)
                if (options and 0b1100_0000 != 0) {
                    throw MqttDecodeException(DecodeFailure.ReservedBitSet(WireField.SubscriptionOptions, options))
                }
                if (options and 0b11 == 3) throw MqttDecodeException(DecodeFailure.InvalidQoS(WireField.SubscriptionOptions))
                if ((options ushr 4) and 0b11 == 3) throw MqttDecodeException(DecodeFailure.InvalidRetainHandling)
                if (options and 0b100 != 0 && isShared(filter)) throw MqttDecodeException(DecodeFailure.NoLocalOnSharedSubscription)
                list.add(Mqtt5Subscription(filter, SubscriptionOptions.wire(options)))
            }
            if (list.isEmpty()) throw MqttDecodeException(DecodeFailure.EmptyList(PacketType.Subscribe))
            return Mqtt5Subscribe(id, list, sink.build())
        }
    }
}

/** A 5.0 SUBACK (§3.9): one reason per subscription, in order. */
class Mqtt5SubAck private constructor(
    val packetId: PacketId,
    val reasons: List<SubAckReason>,
    val properties: AckProperties,
) {
    constructor(packetId: PacketId, reasons: List<SubAckReason>) : this(packetId, reasons, AckProperties.None)

    fun withProperties(v: AckProperties) = Mqtt5SubAck(packetId, reasons, v)

    fun wireSize(): Int = ListAck.wireSize(PacketType.SubAck, reasons, properties)

    fun encodeInto(out: WriteBuffer) = ListAck.encode(out, PacketType.SubAck, 0x90, packetId, reasons, properties)

    override fun toString(): String = "Mqtt5SubAck(${packetId.value}, $reasons, $properties)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5SubAck {
            val r = body(input, frame, PacketType.SubAck)
            val id = packetIdOf(r)
            val sink = CommonSink()
            skipTo(r, PropertyReader.read(input, r.end - frame.remainingLength, r.at, r.end, Host.SubAck, sink))
            if (r.left == 0) throw MqttDecodeException(DecodeFailure.EmptyList(PacketType.SubAck))
            val reasons = ArrayList<SubAckReason>(r.left)
            while (r.left > 0) reasons.add(SubAckReason.of(r.byte(WireField.ReasonCode)))
            return Mqtt5SubAck(id, reasons, AckProperties.of(sink))
        }
    }
}

/** A 5.0 UNSUBSCRIBE (§3.10): an identifier, user properties and at least one topic filter. */
class Mqtt5Unsubscribe private constructor(
    val packetId: PacketId,
    val filters: List<String>,
    val userProperties: UserProperties,
) {
    constructor(packetId: PacketId, filters: List<String>) : this(packetId, filters, UserProperties.Empty)

    fun withUserProperties(v: UserProperties) = Mqtt5Unsubscribe(packetId, filters, v)

    /** @throws MqttEncodeException */
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Unsubscribe, sizes().last().toLong())

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val sizes = sizes()
        val remaining = sizes.last()
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.Unsubscribe, remaining.toLong()))
        MqttFrames.writeHeader(out, 0xA2, remaining)
        out.writeShort(packetId.value.toShort())
        PropertyWriter.write(out, sizes[filters.size]) { user(userProperties) }
        for (i in filters.indices) MqttText.write(out, filters[i], sizes[i])
    }

    private fun sizes(): IntArray {
        if (filters.isEmpty()) throw MqttEncodeException(EncodeRefusal.EmptyList(PacketType.Unsubscribe))
        val n = filters.size
        val sizes = IntArray(n + 2)
        val content = PropertyWriter.size { user(userProperties) }
        sizes[n] = content
        var remaining = 2L + PropertyWriter.blockBytes(content)
        for (i in 0 until n) {
            sizes[i] = MqttText.size(filters[i], WireField.TopicFilter, TextKind.TopicFilter)
            remaining += 2 + sizes[i]
        }
        MqttFrames.totalBytes(PacketType.Unsubscribe, remaining)
        sizes[n + 1] = remaining.toInt()
        return sizes
    }

    override fun toString(): String = "Mqtt5Unsubscribe(${packetId.value}, $filters, $userProperties)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5Unsubscribe {
            val r = body(input, frame, PacketType.Unsubscribe)
            val id = packetIdOf(r)
            val sink = CommonSink()
            skipTo(r, PropertyReader.read(input, r.end - frame.remainingLength, r.at, r.end, Host.Unsubscribe, sink))
            val list = ArrayList<String>()
            while (r.left > 0) list.add(r.text(WireField.TopicFilter, TextKind.TopicFilter))
            if (list.isEmpty()) throw MqttDecodeException(DecodeFailure.EmptyList(PacketType.Unsubscribe))
            return Mqtt5Unsubscribe(id, list, sink.userProperties())
        }
    }
}

/** A 5.0 UNSUBACK (§3.11): one reason per topic filter, in order. */
class Mqtt5UnsubAck private constructor(
    val packetId: PacketId,
    val reasons: List<UnsubAckReason>,
    val properties: AckProperties,
) {
    constructor(packetId: PacketId, reasons: List<UnsubAckReason>) : this(packetId, reasons, AckProperties.None)

    fun withProperties(v: AckProperties) = Mqtt5UnsubAck(packetId, reasons, v)

    fun wireSize(): Int = ListAck.wireSize(PacketType.UnsubAck, reasons, properties)

    fun encodeInto(out: WriteBuffer) = ListAck.encode(out, PacketType.UnsubAck, 0xB0, packetId, reasons, properties)

    override fun toString(): String = "Mqtt5UnsubAck(${packetId.value}, $reasons, $properties)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5UnsubAck {
            val r = body(input, frame, PacketType.UnsubAck)
            val id = packetIdOf(r)
            val sink = CommonSink()
            skipTo(r, PropertyReader.read(input, r.end - frame.remainingLength, r.at, r.end, Host.UnsubAck, sink))
            if (r.left == 0) throw MqttDecodeException(DecodeFailure.EmptyList(PacketType.UnsubAck))
            val reasons = ArrayList<UnsubAckReason>(r.left)
            while (r.left > 0) reasons.add(UnsubAckReason.of(r.byte(WireField.ReasonCode)))
            return Mqtt5UnsubAck(id, reasons, AckProperties.of(sink))
        }
    }
}

private object ListAck {
    fun wireSize(
        type: PacketType,
        reasons: List<ReasonCode>,
        properties: AckProperties,
    ): Int = MqttFrames.totalBytes(type, remaining(type, reasons, PropertyWriter.size { properties.write(this) }))

    fun encode(
        out: WriteBuffer,
        type: PacketType,
        firstByte: Int,
        id: PacketId,
        reasons: List<ReasonCode>,
        properties: AckProperties,
    ) {
        val content = PropertyWriter.size { properties.write(this) }
        val remaining = remaining(type, reasons, content)
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(type, remaining))
        MqttFrames.writeHeader(out, firstByte, remaining.toInt())
        out.writeShort(id.value.toShort())
        PropertyWriter.write(out, content) { properties.write(this) }
        for (reason in reasons) out.writeByte(reason.raw.toByte())
    }

    private fun remaining(
        type: PacketType,
        reasons: List<ReasonCode>,
        content: Int,
    ): Long {
        if (reasons.isEmpty()) throw MqttEncodeException(EncodeRefusal.EmptyList(type))
        return 2L + PropertyWriter.blockBytes(content) + reasons.size
    }
}

private fun body(
    input: ReadBuffer,
    frame: FixedHeader,
    type: PacketType,
): BodyReader {
    val start = input.position() + frame.headerBytes
    return BodyReader(input, type, start, start + frame.remainingLength)
}

private fun packetIdOf(r: BodyReader): PacketId {
    val id = r.short(WireField.PacketIdentifier)
    if (id == 0) throw MqttDecodeException(DecodeFailure.ZeroPacketId(r.type))
    return PacketId.unchecked(id)
}

private fun skipTo(
    r: BodyReader,
    index: Int,
) {
    r.sub(index - r.at, WireField.PropertyLength)
}
