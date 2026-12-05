@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer

/** The Will of a 5.0 CONNECT (§3.1.2.5, §3.1.3.2). */
sealed interface Mqtt5Will {
    object None : Mqtt5Will {
        override fun toString(): String = "Mqtt5Will.None"
    }

    /** [payload]'s remaining bytes are the message; the codec never moves its position. */
    class Message(
        val topic: String,
        val payload: ReadBuffer,
        val qos: QoS,
        val retain: Retain,
        val properties: WillProperties,
    ) : Mqtt5Will {
        override fun toString(): String = "Mqtt5Will.Message($topic, ${payload.remaining()} B, $qos, $retain, $properties)"
    }
}

/** 5.0 credentials (§3.1.3.5, §3.1.3.6): unlike 3.1.1, a password may come without a user name. */
sealed interface Mqtt5Credentials {
    object None : Mqtt5Credentials {
        override fun toString(): String = "Mqtt5Credentials.None"
    }

    class Username(
        val username: String,
    ) : Mqtt5Credentials {
        override fun toString(): String = "Mqtt5Credentials.Username($username)"
    }

    class Password(
        val password: ReadBuffer,
    ) : Mqtt5Credentials {
        override fun toString(): String = "Mqtt5Credentials.Password(${password.remaining()} B)"
    }

    class UsernameAndPassword(
        val username: String,
        val password: ReadBuffer,
    ) : Mqtt5Credentials {
        override fun toString(): String = "Mqtt5Credentials.UsernameAndPassword($username, ${password.remaining()} B)"
    }
}

/**
 * A 5.0 CONNECT (§3.1). Built from a client identifier, then `with…` for the rest: defaults are a
 * 60 s keep alive, a clean start, no will, no credentials and [ConnectProperties.Default].
 */
class Mqtt5Connect private constructor(
    val clientId: String,
    val keepAlive: KeepAlive,
    val sessionStart: SessionStart,
    val will: Mqtt5Will,
    val credentials: Mqtt5Credentials,
    val properties: ConnectProperties,
) {
    constructor(clientId: String) : this(
        clientId,
        KeepAlive.seconds(60),
        SessionStart.Clean,
        Mqtt5Will.None,
        Mqtt5Credentials.None,
        ConnectProperties.Default,
    )

    fun withKeepAlive(v: KeepAlive) = Mqtt5Connect(clientId, v, sessionStart, will, credentials, properties)

    fun withSessionStart(v: SessionStart) = Mqtt5Connect(clientId, keepAlive, v, will, credentials, properties)

    fun withWill(v: Mqtt5Will) = Mqtt5Connect(clientId, keepAlive, sessionStart, v, credentials, properties)

    fun withCredentials(v: Mqtt5Credentials) = Mqtt5Connect(clientId, keepAlive, sessionStart, will, v, properties)

    fun withProperties(v: ConnectProperties) = Mqtt5Connect(clientId, keepAlive, sessionStart, will, credentials, v)

    /** @throws MqttEncodeException */
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Connect, Sizes().remaining)

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val sizes = Sizes()
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.Connect, sizes.remaining))
        MqttFrames.writeHeader(out, 0x10, sizes.remaining.toInt())
        out.writeShort(4)
        out.writeByte('M'.code.toByte())
        out.writeByte('Q'.code.toByte())
        out.writeByte('T'.code.toByte())
        out.writeByte('T'.code.toByte())
        out.writeByte(5)
        out.writeByte(flags().toByte())
        out.writeShort(keepAlive.seconds.toShort())
        PropertyWriter.write(out, sizes.properties) { properties.write(this) }
        MqttText.write(out, clientId, sizes.clientId)
        val w = will
        if (w is Mqtt5Will.Message) {
            PropertyWriter.write(out, sizes.willProperties) { w.properties.write(this) }
            MqttText.write(out, w.topic, sizes.willTopic)
            MqttText.writeBinary(out, w.payload)
        }
        when (val c = credentials) {
            Mqtt5Credentials.None -> Unit
            is Mqtt5Credentials.Username -> MqttText.write(out, c.username, sizes.username)
            is Mqtt5Credentials.Password -> MqttText.writeBinary(out, c.password)
            is Mqtt5Credentials.UsernameAndPassword -> {
                MqttText.write(out, c.username, sizes.username)
                MqttText.writeBinary(out, c.password)
            }
        }
    }

    private fun flags(): Int {
        var f = if (sessionStart == SessionStart.Clean) 0b10 else 0
        val w = will
        if (w is Mqtt5Will.Message) f = f or 0b100 or (w.qos.level shl 3) or (if (w.retain == Retain.Retained) 0b10_0000 else 0)
        return f or
            when (credentials) {
                Mqtt5Credentials.None -> 0
                is Mqtt5Credentials.Username -> 0b1000_0000
                is Mqtt5Credentials.Password -> 0b0100_0000
                is Mqtt5Credentials.UsernameAndPassword -> 0b1100_0000
            }
    }

    private inner class Sizes {
        val clientId = MqttText.size(this@Mqtt5Connect.clientId, WireField.ClientId, TextKind.Plain)
        val properties = PropertyWriter.size { this@Mqtt5Connect.properties.write(this) }
        var willProperties = 0
        var willTopic = 0
        var username = 0
        var remaining = 10L + PropertyWriter.blockBytes(properties) + 2 + clientId

        init {
            val w = will
            if (w is Mqtt5Will.Message) {
                willProperties = PropertyWriter.size { w.properties.write(this) }
                willTopic = MqttText.size(w.topic, WireField.WillTopic, TextKind.TopicName)
                if (willTopic == 0) throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.WillTopic, TextProblem.Empty))
                remaining += PropertyWriter.blockBytes(willProperties) + 2 + willTopic + 2 +
                    MqttText.binarySize(w.payload, WireField.WillPayload)
            }
            when (val c = credentials) {
                Mqtt5Credentials.None -> Unit
                is Mqtt5Credentials.Username -> {
                    username = MqttText.size(c.username, WireField.Username, TextKind.Plain)
                    remaining += 2 + username
                }
                is Mqtt5Credentials.Password -> remaining += 2 + MqttText.binarySize(c.password, WireField.Password)
                is Mqtt5Credentials.UsernameAndPassword -> {
                    username = MqttText.size(c.username, WireField.Username, TextKind.Plain)
                    remaining += 2 + username + 2 + MqttText.binarySize(c.password, WireField.Password)
                }
            }
        }
    }

    override fun toString(): String = "Mqtt5Connect($clientId, $keepAlive, $sessionStart, $will, $credentials, $properties)"

    companion object {
        /**
         * The CONNECT at [input]'s position; the whole packet must be there. Copies binary fields out
         * of the lent bytes. Does not move the position.
         *
         * @throws MqttDecodeException
         */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5Connect {
            val start = input.position() + frame.headerBytes
            val end = start + frame.remainingLength
            val r = BodyReader(input, PacketType.Connect, start, end)
            val nameLength = r.short(WireField.ProtocolName)
            if (nameLength != 4 ||
                r.byte(WireField.ProtocolName) != 'M'.code ||
                r.byte(WireField.ProtocolName) != 'Q'.code ||
                r.byte(WireField.ProtocolName) != 'T'.code ||
                r.byte(WireField.ProtocolName) != 'T'.code
            ) {
                throw MqttDecodeException(DecodeFailure.InvalidProtocolName)
            }
            val level = r.byte(WireField.ProtocolLevel)
            if (level != 5) throw MqttDecodeException(DecodeFailure.UnsupportedProtocolLevel(level))
            val flags = r.byte(WireField.ConnectFlags)
            if (flags and 1 != 0) throw MqttDecodeException(DecodeFailure.ReservedBitSet(WireField.ConnectFlags, flags))
            val willFlag = flags and 0b100 != 0
            val willQos = (flags ushr 3) and 0b11
            val willRetain = flags and 0b10_0000 != 0
            if (willQos == 3) throw MqttDecodeException(DecodeFailure.InvalidQoS(WireField.WillQoS))
            if (!willFlag && (willQos != 0 || willRetain)) throw MqttDecodeException(DecodeFailure.WillFlagsWithoutWill)
            val keepAlive = KeepAlive.unchecked(r.short(WireField.KeepAlive))
            val propertySink = ConnectProperties.Sink()
            val propertiesAt = r.at
            val afterProperties = PropertyReader.read(input, start, propertiesAt, end, Host.Connect, propertySink)
            r.sub(afterProperties - r.at, WireField.PropertyLength)
            val clientId = r.text(WireField.ClientId, TextKind.Plain)
            val will =
                if (willFlag) {
                    val willSink = WillProperties.Sink()
                    val willAt = r.at
                    val afterWill = PropertyReader.read(input, start, willAt, end, Host.Will, willSink)
                    r.sub(afterWill - r.at, WireField.PropertyLength)
                    val topic = r.text(WireField.WillTopic, TextKind.TopicName)
                    if (topic.isEmpty()) throw MqttDecodeException(DecodeFailure.InvalidText(WireField.WillTopic, TextProblem.Empty))
                    Mqtt5Will.Message(
                        topic,
                        r.binary(WireField.WillPayload),
                        QoS.ofLevel(willQos),
                        if (willRetain) Retain.Retained else Retain.NotRetained,
                        if (afterWill == willAt + 1) WillProperties.Default else willSink.build(),
                    )
                } else {
                    Mqtt5Will.None
                }
            val hasUsername = flags and 0b1000_0000 != 0
            val hasPassword = flags and 0b0100_0000 != 0
            val credentials =
                when {
                    hasUsername && hasPassword ->
                        Mqtt5Credentials.UsernameAndPassword(r.text(WireField.Username, TextKind.Plain), r.binary(WireField.Password))
                    hasUsername -> Mqtt5Credentials.Username(r.text(WireField.Username, TextKind.Plain))
                    hasPassword -> Mqtt5Credentials.Password(r.binary(WireField.Password))
                    else -> Mqtt5Credentials.None
                }
            r.expectEnd(WireField.Password)
            val session = if (flags and 0b10 != 0) SessionStart.Clean else SessionStart.Resume
            val properties = if (afterProperties == propertiesAt + 1) ConnectProperties.Default else propertySink.build()
            return Mqtt5Connect(clientId, keepAlive, session, will, credentials, properties)
        }
    }
}
