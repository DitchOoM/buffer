@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.getUnsignedShort
import kotlin.jvm.JvmInline

/**
 * The 3.1.1 packets that carry only a packet identifier (§3.4 to §3.7, §3.11). Always 4 bytes.
 * Decoding answers the identifier; nothing allocates.
 */
enum class Mqtt311Ack(
    val type: PacketType,
) {
    PubAck(PacketType.PubAck),
    PubRec(PacketType.PubRec),
    PubRel(PacketType.PubRel),
    PubComp(PacketType.PubComp),
    UnsubAck(PacketType.UnsubAck),
    ;

    /**
     * The identifier of the whole packet at [input]'s position. Does not move the position.
     *
     * @throws MqttDecodeException for a length other than 2 or an identifier of 0.
     */
    fun decode(
        input: ReadBuffer,
        frame: FixedHeader,
    ): PacketId {
        if (frame.remainingLength != 2) {
            throw MqttDecodeException(DecodeFailure.LengthMismatch(type, WireField.RemainingLength, frame.remainingLength, 2))
        }
        val id = input.getUnsignedShort(input.position() + 2).toInt()
        if (id == 0) throw MqttDecodeException(DecodeFailure.ZeroPacketId(type))
        return PacketId.unchecked(id)
    }

    fun encodeInto(
        out: WriteBuffer,
        id: PacketId,
    ) {
        MqttFrames.requireRoom(out, WIRE_SIZE)
        out.writeByte(((type.nibble shl 4) or firstByteFlags()).toByte())
        out.writeByte(2)
        out.writeShort(id.value.toShort())
    }

    private fun firstByteFlags(): Int = if (this == PubRel) 0b0010 else 0

    companion object {
        const val WIRE_SIZE: Int = 4
    }
}

/** The 3.1.1 packets with no body (§3.12 to §3.14). Always 2 bytes. */
enum class Mqtt311Empty(
    val type: PacketType,
) {
    PingReq(PacketType.PingReq),
    PingResp(PacketType.PingResp),
    Disconnect(PacketType.Disconnect),
    ;

    /** @throws MqttDecodeException unless the remaining length is 0. */
    fun check(frame: FixedHeader) {
        if (frame.remainingLength != 0) {
            throw MqttDecodeException(DecodeFailure.LengthMismatch(type, WireField.RemainingLength, frame.remainingLength, 0))
        }
    }

    fun encodeInto(out: WriteBuffer) {
        MqttFrames.requireRoom(out, WIRE_SIZE)
        out.writeByte((type.nibble shl 4).toByte())
        out.writeByte(0)
    }

    companion object {
        const val WIRE_SIZE: Int = 2
    }
}

/** A CONNACK return code (§3.2.2.3). Frozen: the 3.1.1 set never grows; other bytes are [Unrecognized]. */
sealed interface ConnectReturnCode {
    val raw: Int

    object Accepted : ConnectReturnCode {
        override val raw: Int get() = 0
    }

    object UnacceptableProtocolVersion : Refusal {
        override val raw: Int get() = 1
    }

    object IdentifierRejected : Refusal {
        override val raw: Int get() = 2
    }

    object ServerUnavailable : Refusal {
        override val raw: Int get() = 3
    }

    object BadUsernameOrPassword : Refusal {
        override val raw: Int get() = 4
    }

    object NotAuthorized : Refusal {
        override val raw: Int get() = 5
    }

    /** Every code but [Accepted]: the server refused the connection. */
    sealed interface Refusal : ConnectReturnCode

    /** A byte 3.1.1 does not define (6 to 255), taken as a refusal. One shared instance per byte. */
    class Unrecognized private constructor(
        override val raw: Int,
    ) : Refusal {
        override fun toString(): String = "ConnectReturnCode.Unrecognized($raw)"

        internal companion object {
            val table: Array<Unrecognized> = Array(256) { Unrecognized(it) }
        }
    }

    companion object {
        fun of(raw: Int): ConnectReturnCode =
            when (raw) {
                0 -> Accepted
                1 -> UnacceptableProtocolVersion
                2 -> IdentifierRejected
                3 -> ServerUnavailable
                4 -> BadUsernameOrPassword
                5 -> NotAuthorized
                else -> Unrecognized.table[raw and 0xFF]
            }
    }
}

/** A 3.1.1 CONNACK (§3.2): session present and the return code. One `Int`; always 4 bytes. */
@JvmInline
value class Mqtt311ConnAck private constructor(
    // bit 8 session present, bits 0-7 return code
    private val bits: Int,
) {
    val sessionPresent: SessionPresent get() = if (bits and 0x100 != 0) SessionPresent.Present else SessionPresent.Absent

    val returnCode: ConnectReturnCode get() = ConnectReturnCode.of(bits and 0xFF)

    fun encodeInto(out: WriteBuffer) {
        MqttFrames.requireRoom(out, WIRE_SIZE)
        out.writeByte(0x20)
        out.writeByte(2)
        out.writeByte((bits ushr 8).toByte())
        out.writeByte(bits.toByte())
    }

    override fun toString(): String = "Mqtt311ConnAck($sessionPresent, $returnCode)"

    companion object {
        const val WIRE_SIZE: Int = 4

        fun accepted(sessionPresent: SessionPresent): Mqtt311ConnAck =
            Mqtt311ConnAck(if (sessionPresent == SessionPresent.Present) 0x100 else 0)

        /** A refusal never has a session present (§3.2.2.2). */
        fun refused(code: ConnectReturnCode.Refusal): Mqtt311ConnAck = Mqtt311ConnAck(code.raw and 0xFF)

        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt311ConnAck {
            if (frame.remainingLength != 2) {
                throw MqttDecodeException(
                    DecodeFailure.LengthMismatch(PacketType.ConnAck, WireField.RemainingLength, frame.remainingLength, 2),
                )
            }
            val at = input.position() + 2
            val flags = input[at].toInt() and 0xFF
            if (flags and 0xFE != 0) throw MqttDecodeException(DecodeFailure.ReservedBitSet(WireField.ConnAckFlags, flags))
            val code = input[at + 1].toInt() and 0xFF
            if (flags != 0 && code != 0) throw MqttDecodeException(DecodeFailure.SessionPresentOnRefusal)
            return Mqtt311ConnAck((flags shl 8) or code)
        }
    }
}
