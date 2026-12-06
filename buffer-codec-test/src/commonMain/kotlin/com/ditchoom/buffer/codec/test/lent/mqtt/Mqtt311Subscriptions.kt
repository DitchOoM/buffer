@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer

/** One topic filter of a 3.1.1 SUBSCRIBE and the QoS it asks for. */
class Mqtt311Subscription(
    val filter: String,
    val qos: QoS,
) {
    override fun toString(): String = "Mqtt311Subscription($filter, $qos)"
}

/** A 3.1.1 SUBSCRIBE (§3.8): an identifier and at least one subscription. */
class Mqtt311Subscribe(
    val packetId: PacketId,
    val subscriptions: List<Mqtt311Subscription>,
) {
    /** @throws MqttEncodeException */
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Subscribe, sizes().last().toLong())

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val sizes = sizes()
        val remaining = sizes.last()
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.Subscribe, remaining.toLong()))
        MqttFrames.writeHeader(out, 0x82, remaining)
        out.writeShort(packetId.value.toShort())
        for (i in subscriptions.indices) {
            val s = subscriptions[i]
            MqttText.write(out, s.filter, sizes[i])
            out.writeByte(s.qos.level.toByte())
        }
    }

    /** UTF-8 size per filter, then the remaining length last. */
    private fun sizes(): IntArray {
        if (subscriptions.isEmpty()) throw MqttEncodeException(EncodeRefusal.EmptyList(PacketType.Subscribe))
        val sizes = IntArray(subscriptions.size + 1)
        var remaining = 2L
        for (i in subscriptions.indices) {
            sizes[i] = MqttText.size(subscriptions[i].filter, WireField.TopicFilter, TextKind.TopicFilter)
            remaining += 3 + sizes[i]
        }
        MqttFrames.totalBytes(PacketType.Subscribe, remaining)
        sizes[subscriptions.size] = remaining.toInt()
        return sizes
    }

    override fun toString(): String = "Mqtt311Subscribe(${packetId.value}, $subscriptions)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt311Subscribe {
            val r = bodyOf(input, frame, PacketType.Subscribe)
            val id = readId(r)
            val list = ArrayList<Mqtt311Subscription>()
            while (r.left > 0) {
                val filter = r.text(WireField.TopicFilter, TextKind.TopicFilter)
                val options = r.byte(WireField.SubscriptionOptions)
                if (options and 0xFC != 0) throw MqttDecodeException(DecodeFailure.ReservedBitSet(WireField.SubscriptionOptions, options))
                if (options == 3) throw MqttDecodeException(DecodeFailure.InvalidQoS(WireField.SubscriptionOptions))
                list.add(Mqtt311Subscription(filter, QoS.ofLevel(options)))
            }
            if (list.isEmpty()) throw MqttDecodeException(DecodeFailure.EmptyList(PacketType.Subscribe))
            return Mqtt311Subscribe(id, list)
        }
    }
}

/** A SUBACK return code (§3.9.3). Frozen: other bytes are [Unrecognized]. */
sealed interface SubAckReturnCode {
    val raw: Int

    /** The subscription is in place at this maximum QoS. */
    sealed interface Granted : SubAckReturnCode {
        val qos: QoS
    }

    object GrantedQoS0 : Granted {
        override val raw: Int get() = 0
        override val qos: QoS get() = QoS.AtMostOnce
    }

    object GrantedQoS1 : Granted {
        override val raw: Int get() = 1
        override val qos: QoS get() = QoS.AtLeastOnce
    }

    object GrantedQoS2 : Granted {
        override val raw: Int get() = 2
        override val qos: QoS get() = QoS.ExactlyOnce
    }

    object Failure : SubAckReturnCode {
        override val raw: Int get() = 0x80
    }

    /** A byte 3.1.1 does not define. One shared instance per byte. */
    class Unrecognized private constructor(
        override val raw: Int,
    ) : SubAckReturnCode {
        override fun toString(): String = "SubAckReturnCode.Unrecognized($raw)"

        internal companion object {
            val table: Array<Unrecognized> = Array(256) { Unrecognized(it) }
        }
    }

    companion object {
        fun of(raw: Int): SubAckReturnCode =
            when (raw) {
                0 -> GrantedQoS0
                1 -> GrantedQoS1
                2 -> GrantedQoS2
                0x80 -> Failure
                else -> Unrecognized.table[raw and 0xFF]
            }

        fun granted(qos: QoS): Granted =
            when (qos) {
                QoS.AtMostOnce -> GrantedQoS0
                QoS.AtLeastOnce -> GrantedQoS1
                QoS.ExactlyOnce -> GrantedQoS2
            }
    }
}

/** A 3.1.1 SUBACK (§3.9): one return code per subscription, in order. */
class Mqtt311SubAck(
    val packetId: PacketId,
    val returnCodes: List<SubAckReturnCode>,
) {
    /** @throws MqttEncodeException */
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.SubAck, remaining())

    fun encodeInto(out: WriteBuffer) {
        val remaining = remaining()
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.SubAck, remaining))
        MqttFrames.writeHeader(out, 0x90, remaining.toInt())
        out.writeShort(packetId.value.toShort())
        for (code in returnCodes) out.writeByte(code.raw.toByte())
    }

    private fun remaining(): Long {
        if (returnCodes.isEmpty()) throw MqttEncodeException(EncodeRefusal.EmptyList(PacketType.SubAck))
        return 2L + returnCodes.size
    }

    override fun toString(): String = "Mqtt311SubAck(${packetId.value}, $returnCodes)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt311SubAck {
            val r = bodyOf(input, frame, PacketType.SubAck)
            val id = readId(r)
            if (r.left == 0) throw MqttDecodeException(DecodeFailure.EmptyList(PacketType.SubAck))
            val codes = ArrayList<SubAckReturnCode>(r.left)
            while (r.left > 0) codes.add(SubAckReturnCode.of(r.byte(WireField.ReasonCode)))
            return Mqtt311SubAck(id, codes)
        }
    }
}

/** A 3.1.1 UNSUBSCRIBE (§3.10): an identifier and at least one topic filter. */
class Mqtt311Unsubscribe(
    val packetId: PacketId,
    val filters: List<String>,
) {
    /** @throws MqttEncodeException */
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Unsubscribe, sizes().last().toLong())

    fun encodeInto(out: WriteBuffer) {
        val sizes = sizes()
        val remaining = sizes.last()
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.Unsubscribe, remaining.toLong()))
        MqttFrames.writeHeader(out, 0xA2, remaining)
        out.writeShort(packetId.value.toShort())
        for (i in filters.indices) MqttText.write(out, filters[i], sizes[i])
    }

    private fun sizes(): IntArray {
        if (filters.isEmpty()) throw MqttEncodeException(EncodeRefusal.EmptyList(PacketType.Unsubscribe))
        val sizes = IntArray(filters.size + 1)
        var remaining = 2L
        for (i in filters.indices) {
            sizes[i] = MqttText.size(filters[i], WireField.TopicFilter, TextKind.TopicFilter)
            remaining += 2 + sizes[i]
        }
        MqttFrames.totalBytes(PacketType.Unsubscribe, remaining)
        sizes[filters.size] = remaining.toInt()
        return sizes
    }

    override fun toString(): String = "Mqtt311Unsubscribe(${packetId.value}, $filters)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt311Unsubscribe {
            val r = bodyOf(input, frame, PacketType.Unsubscribe)
            val id = readId(r)
            val list = ArrayList<String>()
            while (r.left > 0) list.add(r.text(WireField.TopicFilter, TextKind.TopicFilter))
            if (list.isEmpty()) throw MqttDecodeException(DecodeFailure.EmptyList(PacketType.Unsubscribe))
            return Mqtt311Unsubscribe(id, list)
        }
    }
}

internal fun bodyOf(
    input: ReadBuffer,
    frame: FixedHeader,
    type: PacketType,
): BodyReader {
    val start = input.position() + frame.headerBytes
    return BodyReader(input, type, start, start + frame.remainingLength)
}

internal fun readId(r: BodyReader): PacketId {
    val id = r.short(WireField.PacketIdentifier)
    if (id == 0) throw MqttDecodeException(DecodeFailure.ZeroPacketId(r.type))
    return PacketId.unchecked(id)
}
