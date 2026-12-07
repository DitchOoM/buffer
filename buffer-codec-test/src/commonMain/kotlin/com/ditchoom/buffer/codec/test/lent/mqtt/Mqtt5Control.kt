@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.getUnsignedShort
import kotlin.jvm.JvmInline

/** A PUBACK or PUBREC read in place: identifier and reason. One `Int`. Properties via [Mqtt5PubAckKind.properties]. */
@JvmInline
value class Mqtt5PublishAck internal constructor(
    private val bits: Int,
) {
    val packetId: PacketId get() = PacketId.unchecked(bits and 0xFFFF)
    val reason: PubAckReason get() = PubAckReason.of(bits ushr 16)

    override fun toString(): String = "Mqtt5PublishAck(${packetId.value}, $reason)"
}

/** A PUBREL or PUBCOMP read in place: identifier and reason. One `Int`. Properties via [Mqtt5PubRelKind.properties]. */
@JvmInline
value class Mqtt5PublishRelease internal constructor(
    private val bits: Int,
) {
    val packetId: PacketId get() = PacketId.unchecked(bits and 0xFFFF)
    val reason: PubRelReason get() = PubRelReason.of(bits ushr 16)

    override fun toString(): String = "Mqtt5PublishRelease(${packetId.value}, $reason)"
}

/** PUBACK and PUBREC (§3.4, §3.5): the QoS 1 acknowledgement and the first QoS 2 step. */
enum class Mqtt5PubAckKind(
    val type: PacketType,
) {
    PubAck(PacketType.PubAck),
    PubRec(PacketType.PubRec),
    ;

    private val host: Host get() = if (this == PubAck) Host.PubAck else Host.PubRec

    /** Identifier and reason of the whole packet at [input]'s position; checks its properties. Allocates nothing. */
    fun decode(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Mqtt5PublishAck = Mqtt5PublishAck(AckWire.decode(input, frame, type, host))

    /** The properties; [AckProperties.None], shared, when there are none. */
    fun properties(
        input: ReadBuffer,
        frame: FixedHeader,
    ): AckProperties = AckWire.properties(input, frame, host)

    fun wireSize(
        reason: PubAckReason,
        properties: AckProperties,
    ): Int = AckWire.wireSize(type, reason, properties)

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(
        out: WriteBuffer,
        id: PacketId,
        reason: PubAckReason,
        properties: AckProperties,
    ) = AckWire.encode(out, type, 0, id, reason, properties)
}

/** PUBREL and PUBCOMP (§3.6, §3.7): the second and third QoS 2 steps. */
enum class Mqtt5PubRelKind(
    val type: PacketType,
) {
    PubRel(PacketType.PubRel),
    PubComp(PacketType.PubComp),
    ;

    private val host: Host get() = if (this == PubRel) Host.PubRel else Host.PubComp

    /** Identifier and reason of the whole packet at [input]'s position; checks its properties. Allocates nothing. */
    fun decode(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Mqtt5PublishRelease = Mqtt5PublishRelease(AckWire.decode(input, frame, type, host))

    fun properties(
        input: ReadBuffer,
        frame: FixedHeader,
    ): AckProperties = AckWire.properties(input, frame, host)

    fun wireSize(
        reason: PubRelReason,
        properties: AckProperties,
    ): Int = AckWire.wireSize(type, reason, properties)

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(
        out: WriteBuffer,
        id: PacketId,
        reason: PubRelReason,
        properties: AckProperties,
    ) = AckWire.encode(out, type, if (this == PubRel) 0b0010 else 0, id, reason, properties)
}

private object AckWire {
    fun decode(
        input: ReadBuffer,
        frame: FixedHeader,
        type: PacketType,
        host: Host,
    ): Int {
        val remaining = frame.remainingLength
        if (remaining < 2) throw MqttDecodeException(DecodeFailure.LengthMismatch(type, WireField.PacketIdentifier, remaining, 2))
        val at = input.position() + frame.headerBytes
        val id = input.getUnsignedShort(at).toInt()
        if (id == 0) throw MqttDecodeException(DecodeFailure.ZeroPacketId(type))
        val reason = if (remaining >= 3) input[at + 2].toInt() and 0xFF else 0
        if (remaining >= 4) {
            val end = PropertyReader.read(input, at, at + 3, at + remaining, host, Discard)
            if (end != at + remaining) {
                throw MqttDecodeException(DecodeFailure.LengthMismatch(type, WireField.PropertyLength, remaining, end - at))
            }
        }
        return id or (reason shl 16)
    }

    fun properties(
        input: ReadBuffer,
        frame: FixedHeader,
        host: Host,
    ): AckProperties {
        val remaining = frame.remainingLength
        if (remaining < 4) return AckProperties.None
        val at = input.position() + frame.headerBytes
        if (input[at + 3].toInt() == 0) return AckProperties.None
        val sink = CommonSink()
        PropertyReader.read(input, at, at + 3, at + remaining, host, sink)
        return AckProperties.of(sink)
    }

    fun wireSize(
        type: PacketType,
        reason: ReasonCode,
        properties: AckProperties,
    ): Int = MqttFrames.totalBytes(type, remaining(reason, properties, contentOf(properties)))

    fun encode(
        out: WriteBuffer,
        type: PacketType,
        flags: Int,
        id: PacketId,
        reason: ReasonCode,
        properties: AckProperties,
    ) {
        val content = contentOf(properties)
        val remaining = remaining(reason, properties, content)
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(type, remaining))
        MqttFrames.writeHeader(out, (type.nibble shl 4) or flags, remaining.toInt())
        out.writeShort(id.value.toShort())
        if (remaining >= 3) out.writeByte(reason.raw.toByte())
        if (remaining >= 4) PropertyWriter.write(out, content) { properties.write(this) }
    }

    private fun contentOf(properties: AckProperties): Int =
        if (properties === AckProperties.None) 0 else PropertyWriter.size { properties.write(this) }

    private fun remaining(
        reason: ReasonCode,
        properties: AckProperties,
        content: Int,
    ): Long =
        when {
            content > 0 -> 3L + PropertyWriter.blockBytes(content)
            reason.raw != 0 -> 3L
            else -> 2L
        }
}

/** The 5.0 packets with no body (§3.12, §3.13). Always 2 bytes. */
enum class Mqtt5Empty(
    val type: PacketType,
) {
    PingReq(PacketType.PingReq),
    PingResp(PacketType.PingResp),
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

/** A reason code and a property block: the body of DISCONNECT and AUTH (§3.14, §3.15). */
private object ReasonBody {
    /** The reason byte; 0 (success / normal) when the body is empty. */
    fun reason(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Int = if (frame.remainingLength == 0) 0 else input[input.position() + frame.headerBytes].toInt() and 0xFF

    /** The body is a reason byte and an empty property block. */
    fun noProperties(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Boolean = input[input.position() + frame.headerBytes + 1].toInt() == 0

    fun <S : CommonSink> properties(
        input: ReadBuffer,
        frame: FixedHeader,
        host: Host,
        sink: S,
    ): S {
        val remaining = frame.remainingLength
        if (remaining < 2) return sink
        val at = input.position() + frame.headerBytes
        val end = PropertyReader.read(input, at, at + 1, at + remaining, host, sink)
        if (end != at + remaining) {
            throw MqttDecodeException(DecodeFailure.LengthMismatch(host.type, WireField.PropertyLength, remaining, end - at))
        }
        return sink
    }

    fun remaining(
        reason: ReasonCode,
        content: Int,
    ): Long =
        when {
            content > 0 -> 1L + PropertyWriter.blockBytes(content)
            reason.raw != 0 -> 1L
            else -> 0L
        }
}

/** A 5.0 DISCONNECT (§3.14). [Normal], shared, is the 2-byte form. */
class Mqtt5Disconnect(
    val reason: DisconnectReason,
    val properties: DisconnectProperties,
) {
    constructor(reason: DisconnectReason) : this(reason, DisconnectProperties.None)

    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Disconnect, ReasonBody.remaining(reason, content()))

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val content = content()
        val remaining = ReasonBody.remaining(reason, content)
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.Disconnect, remaining))
        MqttFrames.writeHeader(out, 0xE0, remaining.toInt())
        if (remaining >= 1) out.writeByte(reason.raw.toByte())
        if (remaining >= 2) PropertyWriter.write(out, content) { properties.write(this) }
    }

    private fun content(): Int = if (properties === DisconnectProperties.None) 0 else PropertyWriter.size { properties.write(this) }

    override fun toString(): String = "Mqtt5Disconnect($reason, $properties)"

    companion object {
        val Normal: Mqtt5Disconnect = Mqtt5Disconnect(ReasonCode.NormalDisconnection, DisconnectProperties.None)

        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5Disconnect {
            if (frame.remainingLength == 0) return Normal
            val reason = DisconnectReason.of(ReasonBody.reason(input, frame))
            if (frame.remainingLength == 1 || frame.remainingLength == 2 && ReasonBody.noProperties(input, frame)) {
                return if (reason === ReasonCode.NormalDisconnection) Normal else Mqtt5Disconnect(reason)
            }
            return Mqtt5Disconnect(reason, ReasonBody.properties(input, frame, Host.Disconnect, DisconnectProperties.Sink()).build())
        }
    }
}

/** A 5.0 AUTH (§3.15). */
class Mqtt5Auth(
    val reason: AuthReason,
    val properties: AuthProperties,
) {
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.Auth, remaining(content()))

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val content = content()
        val remaining = remaining(content)
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.Auth, remaining))
        MqttFrames.writeHeader(out, 0xF0, remaining.toInt())
        if (remaining >= 1) out.writeByte(reason.raw.toByte())
        if (remaining >= 2) PropertyWriter.write(out, content) { properties.write(this) }
    }

    private fun content(): Int = if (properties === AuthProperties.None) 0 else PropertyWriter.size { properties.write(this) }

    // Unlike DISCONNECT, AUTH omits its Property Length only together with a Success reason (§3.15.2.1).
    private fun remaining(content: Int): Long = if (content == 0 && reason.raw == 0) 0L else 1L + PropertyWriter.blockBytes(content)

    override fun toString(): String = "Mqtt5Auth($reason, $properties)"

    companion object {
        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5Auth {
            val remaining = frame.remainingLength
            if (remaining == 0) return Mqtt5Auth(ReasonCode.Success, AuthProperties.None)
            if (remaining == 1) throw MqttDecodeException(DecodeFailure.LengthMismatch(PacketType.Auth, WireField.PropertyLength, 1, 2))
            val reason = AuthReason.of(ReasonBody.reason(input, frame))
            if (remaining == 2 && ReasonBody.noProperties(input, frame)) return Mqtt5Auth(reason, AuthProperties.None)
            return Mqtt5Auth(reason, ReasonBody.properties(input, frame, Host.Auth, AuthProperties.Sink()).build())
        }
    }
}

/** A 5.0 CONNACK (§3.2). A refusal never has a session present. */
class Mqtt5ConnAck private constructor(
    val sessionPresent: SessionPresent,
    val reason: ConnAckReason,
    val properties: ConnAckProperties,
) {
    fun wireSize(): Int = MqttFrames.totalBytes(PacketType.ConnAck, remaining(content()))

    /** @throws MqttEncodeException; nothing is written then. */
    fun encodeInto(out: WriteBuffer) {
        val content = content()
        val remaining = remaining(content)
        MqttFrames.requireRoom(out, MqttFrames.totalBytes(PacketType.ConnAck, remaining))
        MqttFrames.writeHeader(out, 0x20, remaining.toInt())
        out.writeByte(if (sessionPresent == SessionPresent.Present) 1 else 0)
        out.writeByte(reason.raw.toByte())
        PropertyWriter.write(out, content) { properties.write(this) }
    }

    private fun content(): Int = PropertyWriter.size { properties.write(this) }

    private fun remaining(content: Int): Long = 2L + PropertyWriter.blockBytes(content)

    override fun toString(): String = "Mqtt5ConnAck($sessionPresent, $reason, $properties)"

    companion object {
        fun accepted(
            sessionPresent: SessionPresent,
            properties: ConnAckProperties,
        ): Mqtt5ConnAck = Mqtt5ConnAck(sessionPresent, ReasonCode.Success, properties)

        fun refused(
            reason: ConnAckReason.Refusal,
            properties: ConnAckProperties,
        ): Mqtt5ConnAck = Mqtt5ConnAck(SessionPresent.Absent, reason, properties)

        /** @throws MqttDecodeException */
        fun decode(
            input: ReadBuffer,
            frame: FixedHeader,
        ): Mqtt5ConnAck {
            val remaining = frame.remainingLength
            if (remaining < 3) {
                throw MqttDecodeException(DecodeFailure.LengthMismatch(PacketType.ConnAck, WireField.PropertyLength, remaining, 3))
            }
            val at = input.position() + frame.headerBytes
            val flags = input[at].toInt() and 0xFF
            if (flags and 0xFE != 0) throw MqttDecodeException(DecodeFailure.ReservedBitSet(WireField.ConnAckFlags, flags))
            val reason = ConnAckReason.of(input[at + 1].toInt() and 0xFF)
            if (flags != 0 && reason != ReasonCode.Success) throw MqttDecodeException(DecodeFailure.SessionPresentOnRefusal)
            val sink = ConnAckProperties.Sink()
            val end = PropertyReader.read(input, at, at + 2, at + remaining, Host.ConnAck, sink)
            if (end != at + remaining) {
                throw MqttDecodeException(DecodeFailure.LengthMismatch(PacketType.ConnAck, WireField.PropertyLength, remaining, end - at))
            }
            val present = if (flags != 0) SessionPresent.Present else SessionPresent.Absent
            val properties = if (end == at + 3) ConnAckProperties.Default else sink.build()
            return Mqtt5ConnAck(present, reason, properties)
        }
    }
}
