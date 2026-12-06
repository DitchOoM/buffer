@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer

/** The Will of a 3.1.1 CONNECT (§3.1.2.5): none, or a message the server publishes if we vanish. */
sealed interface Mqtt311Will {
    object None : Mqtt311Will {
        override fun toString(): String = "Mqtt311Will.None"
    }

    /** [payload]'s remaining bytes are the message; the codec never moves its position. */
    class Message(
        val topic: String,
        val payload: ReadBuffer,
        val qos: QoS,
        val retain: Retain,
    ) : Mqtt311Will {
        override fun toString(): String = "Mqtt311Will.Message($topic, ${payload.remaining()} B, $qos, $retain)"
    }
}

/** 3.1.1 credentials (§3.1.2.8, §3.1.2.9). A password without a user name cannot be sent on 3.1.1. */
sealed interface Mqtt311Credentials {
    object None : Mqtt311Credentials {
        override fun toString(): String = "Mqtt311Credentials.None"
    }

    class Username(
        val username: String,
    ) : Mqtt311Credentials {
        override fun toString(): String = "Mqtt311Credentials.Username($username)"
    }

    /** [password]'s remaining bytes; the codec never moves its position. */
    class UsernameAndPassword(
        val username: String,
        val password: ReadBuffer,
    ) : Mqtt311Credentials {
        override fun toString(): String = "Mqtt311Credentials.UsernameAndPassword($username, ${password.remaining()} B)"
    }
}

/**
 * A 3.1.1 CONNECT (§3.1). Built from a client identifier, then `with…` for the rest:
 * defaults are a 60 s keep alive, a clean session, no will and no credentials.
 */
class Mqtt311Connect private constructor(
    val clientId: String,
    val keepAlive: KeepAlive,
    val sessionStart: SessionStart,
    val will: Mqtt311Will,
    val credentials: Mqtt311Credentials,
) {
    constructor(clientId: String) : this(clientId, KeepAlive.seconds(60), SessionStart.Clean, Mqtt311Will.None, Mqtt311Credentials.None)

    fun withKeepAlive(keepAlive: KeepAlive): Mqtt311Connect = Mqtt311Connect(clientId, keepAlive, sessionStart, will, credentials)

    fun withSessionStart(sessionStart: SessionStart): Mqtt311Connect = Mqtt311Connect(clientId, keepAlive, sessionStart, will, credentials)

    fun withWill(will: Mqtt311Will): Mqtt311Connect = Mqtt311Connect(clientId, keepAlive, sessionStart, will, credentials)

    fun withCredentials(credentials: Mqtt311Credentials): Mqtt311Connect =
        Mqtt311Connect(clientId, keepAlive, sessionStart, will, credentials)

    /** @throws com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException */
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Connect, Sizes().remaining)

    /** @throws com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val sizes = Sizes()
        val total = MqttFrames.totalBytes(PacketType.Connect, sizes.remaining)
        MqttFrames.requireRoom(out, total)
        MqttFrames.writeHeader(out, PacketType.Connect.nibble shl 4, sizes.remaining.toInt())
        out.writeShort(4)
        out.writeByte('M'.code.toByte())
        out.writeByte('Q'.code.toByte())
        out.writeByte('T'.code.toByte())
        out.writeByte('T'.code.toByte())
        out.writeByte(4)
        out.writeByte(flags().toByte())
        out.writeShort(keepAlive.seconds.toShort())
        MqttText.write(out, clientId, sizes.clientId)
        val w = will
        if (w is Mqtt311Will.Message) {
            MqttText.write(out, w.topic, sizes.willTopic)
            MqttText.writeBinary(out, w.payload)
        }
        when (val c = credentials) {
            Mqtt311Credentials.None -> Unit
            is Mqtt311Credentials.Username -> MqttText.write(out, c.username, sizes.username)
            is Mqtt311Credentials.UsernameAndPassword -> {
                MqttText.write(out, c.username, sizes.username)
                MqttText.writeBinary(out, c.password)
            }
        }
    }

    private fun flags(): Int {
        var f = if (sessionStart == SessionStart.Clean) 0b10 else 0
        val w = will
        if (w is Mqtt311Will.Message) {
            f = f or 0b100 or (w.qos.level shl 3) or (if (w.retain == Retain.Retained) 0b10_0000 else 0)
        }
        f =
            f or
            when (credentials) {
                Mqtt311Credentials.None -> 0
                is Mqtt311Credentials.Username -> 0b1000_0000
                is Mqtt311Credentials.UsernameAndPassword -> 0b1100_0000
            }
        return f
    }

    private inner class Sizes {
        val clientId = MqttText.size(this@Mqtt311Connect.clientId, WireField.ClientId, TextKind.Plain)
        var willTopic = 0
        var username = 0
        var remaining = 10L + 2 + clientId

        init {
            val w = will
            if (w is Mqtt311Will.Message) {
                willTopic = MqttText.size(w.topic, WireField.WillTopic, TextKind.TopicName)
                if (willTopic == 0) {
                    throw com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException(
                        com.ditchoom.buffer.codec.test.lent.mqtt.EncodeRefusal
                            .InvalidText(WireField.WillTopic, TextProblem.Empty),
                    )
                }
                remaining += 2 + willTopic + 2 + MqttText.binarySize(w.payload, WireField.WillPayload)
            }
            when (val c = credentials) {
                Mqtt311Credentials.None -> Unit
                is Mqtt311Credentials.Username -> {
                    username = MqttText.size(c.username, WireField.Username, TextKind.Plain)
                    remaining += 2 + username
                }
                is Mqtt311Credentials.UsernameAndPassword -> {
                    username = MqttText.size(c.username, WireField.Username, TextKind.Plain)
                    remaining += 2 + username + 2 + MqttText.binarySize(c.password, WireField.Password)
                }
            }
        }
    }

    override fun toString(): String = "Mqtt311Connect($clientId, $keepAlive, $sessionStart, $will, $credentials)"

    companion object {
        /**
         * The CONNECT at [input]'s position; the whole packet must be there. Copies the will
         * payload and password out of the lent bytes. Does not move the position.
         *
         * @throws MqttDecodeException
         */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt311Connect {
            val start = input.position() + frame.headerBytes
            val r = BodyReader(input, PacketType.Connect, start, start + frame.remainingLength)
            readProtocolName(r)
            val level = r.byte(WireField.ProtocolLevel)
            if (level != 4) throw MqttDecodeException(DecodeFailure.UnsupportedProtocolLevel(level))
            val flags = r.byte(WireField.ConnectFlags)
            if (flags and 1 != 0) throw MqttDecodeException(DecodeFailure.ReservedBitSet(WireField.ConnectFlags, flags))
            val willFlag = flags and 0b100 != 0
            val willQos = (flags ushr 3) and 0b11
            val willRetain = flags and 0b10_0000 != 0
            if (willQos == 3) throw MqttDecodeException(DecodeFailure.InvalidQoS(WireField.WillQoS))
            if (!willFlag && (willQos != 0 || willRetain)) throw MqttDecodeException(DecodeFailure.WillFlagsWithoutWill)
            val hasUsername = flags and 0b1000_0000 != 0
            val hasPassword = flags and 0b0100_0000 != 0
            if (hasPassword && !hasUsername) throw MqttDecodeException(DecodeFailure.PasswordWithoutUsername)
            val keepAlive = KeepAlive.unchecked(r.short(WireField.KeepAlive))
            val clientId = r.text(WireField.ClientId, TextKind.Plain)
            val will =
                if (willFlag) {
                    val topic = r.text(WireField.WillTopic, TextKind.TopicName)
                    if (topic.isEmpty()) throw MqttDecodeException(DecodeFailure.InvalidText(WireField.WillTopic, TextProblem.Empty))
                    Mqtt311Will.Message(
                        topic,
                        r.binary(WireField.WillPayload),
                        QoS.ofLevel(willQos),
                        if (willRetain) Retain.Retained else Retain.NotRetained,
                    )
                } else {
                    Mqtt311Will.None
                }
            val credentials =
                when {
                    hasPassword ->
                        Mqtt311Credentials.UsernameAndPassword(
                            r.text(WireField.Username, TextKind.Plain),
                            r.binary(WireField.Password),
                        )
                    hasUsername -> Mqtt311Credentials.Username(r.text(WireField.Username, TextKind.Plain))
                    else -> Mqtt311Credentials.None
                }
            r.expectEnd(WireField.Password)
            val session = if (flags and 0b10 != 0) SessionStart.Clean else SessionStart.Resume
            return Mqtt311Connect(clientId, keepAlive, session, will, credentials)
        }

        private fun readProtocolName(r: BodyReader) {
            val length = r.short(WireField.ProtocolName)
            if (length != 4) throw MqttDecodeException(DecodeFailure.InvalidProtocolName)
            if (r.byte(WireField.ProtocolName) != 'M'.code ||
                r.byte(WireField.ProtocolName) != 'Q'.code ||
                r.byte(WireField.ProtocolName) != 'T'.code ||
                r.byte(WireField.ProtocolName) != 'T'.code
            ) {
                throw MqttDecodeException(DecodeFailure.InvalidProtocolName)
            }
        }
    }
}
