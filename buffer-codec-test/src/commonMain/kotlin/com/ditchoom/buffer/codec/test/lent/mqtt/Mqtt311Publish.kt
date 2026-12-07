@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.getUnsignedShort
import com.ditchoom.buffer.writeBytes
import kotlin.jvm.JvmInline

/**
 * The head of a 3.1.1 PUBLISH (§3.3): everything but the payload, located in the lent bytes and
 * checked, nothing copied. One `Long`. Its accessors take the same input, positioned at the
 * packet's first byte, that [Mqtt311Publish.head] read.
 */
@JvmInline
value class Mqtt311PublishHead internal constructor(
    // bits 0-27 remaining length, 28-43 topic length, 44-59 packet id, 60-63 header flags
    private val bits: Long,
) {
    private val flags: Int get() = (bits ushr 60).toInt() and 0x0F
    private val remainingLength: Int get() = (bits and 0x0FFF_FFFF).toInt()
    private val headerBytes: Int get() =
        1 +
            com.ditchoom.buffer.codec.test.lent.mqtt.VariableByteInteger
                .size(remainingLength)

    val delivery: Delivery get() = Delivery.fromWire(flags, ((bits ushr 44) and 0xFFFF).toInt())

    val retain: Retain get() = if (flags and 1 != 0) Retain.Retained else Retain.NotRetained

    /** UTF-8 bytes of the topic name. */
    val topicLength: Int get() = ((bits ushr 28) and 0xFFFF).toInt()

    /** Where the payload starts, counted from the packet's first byte. */
    val payloadOffset: Int get() = headerBytes + 2 + topicLength + (if (flags and 0b0110 != 0) 2 else 0)

    val payloadLength: Int get() = headerBytes + remainingLength - payloadOffset

    /** The topic name as a string. Allocates the string. */
    fun topic(input: ReadBuffer): String = MqttText.read(input, input.position() + headerBytes + 2, topicLength)

    /** Runs [block] with [input] narrowed to the topic name's bytes, then restores it. Allocates nothing. */
    inline fun <R> withTopic(
        input: ReadBuffer,
        block: (ReadBuffer) -> R,
    ): R = narrowed(input, topicOffset, topicLength, block)

    /** Runs [block] with [input] narrowed to the payload, which must be whole in [input], then restores it. */
    inline fun <R> withPayload(
        input: ReadBuffer,
        block: (ReadBuffer) -> R,
    ): R = narrowed(input, payloadOffset, payloadLength, block)

    @PublishedApi internal val topicOffset: Int get() = headerBytes + 2

    override fun toString(): String = "Mqtt311PublishHead($delivery, $retain, topic=$topicLength B, payload=$payloadLength B)"

    internal companion object {
        fun of(
            flags: Int,
            packetId: Int,
            topicLength: Int,
            remainingLength: Int,
        ): Mqtt311PublishHead =
            Mqtt311PublishHead(
                remainingLength.toLong() or (topicLength.toLong() shl 28) or (packetId.toLong() shl 44) or (flags.toLong() shl 60),
            )
    }
}

/** MQTT 3.1.1 PUBLISH (§3.3). */
object Mqtt311Publish {
    /**
     * How many bytes, from the packet's first byte, [head] needs. While [input] holds fewer, the
     * answer is the least that lets it say more; offer that many and ask again. The payload is
     * not counted, so it can be read in pieces.
     */
    fun headBytes(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Int {
        val lengthAt = frame.headerBytes
        if (input.remaining() < lengthAt + 2) return lengthAt + 2
        val topicLength = input.getUnsignedShort(input.position() + lengthAt).toInt()
        return lengthAt + 2 + topicLength + (if (frame.flags and 0b0110 != 0) 2 else 0)
    }

    /**
     * The head of the PUBLISH at [input]'s position, which must hold [headBytes] bytes. Checks the
     * topic name and the packet identifier; copies nothing and does not move the position.
     *
     * @throws MqttDecodeException
     */
    fun head(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Mqtt311PublishHead {
        val start = input.position()
        val flags = frame.flags
        val acknowledged = flags and 0b0110 != 0
        val topicAt = start + frame.headerBytes
        val bodyEnd = start + frame.totalBytes
        if (topicAt + 2 > bodyEnd) mismatch(frame, 2)
        val topicLength = input.getUnsignedShort(topicAt).toInt()
        val fixed = 2 + topicLength + (if (acknowledged) 2 else 0)
        if (fixed > frame.remainingLength) mismatch(frame, fixed)
        if (topicLength == 0) throw MqttDecodeException(DecodeFailure.InvalidText(WireField.TopicName, TextProblem.Empty))
        MqttText.validate(input, topicAt + 2, topicLength, WireField.TopicName, TextKind.TopicName)
        var packetId = 0
        if (acknowledged) {
            packetId = input.getUnsignedShort(topicAt + 2 + topicLength).toInt()
            if (packetId == 0) throw MqttDecodeException(DecodeFailure.ZeroPacketId(PacketType.Publish))
        }
        return Mqtt311PublishHead.of(flags, packetId, topicLength, frame.remainingLength)
    }

    /** Bytes the whole PUBLISH takes. @throws com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException for a topic that cannot be sent. */
    fun wireSize(
        delivery: Delivery,
        topic: String,
        payloadBytes: Int,
    ): Int = MqttFrames.totalBytes(PacketType.Publish, remainingLength(delivery, topicSize(topic), payloadBytes))

    /**
     * Writes the whole PUBLISH: header, topic, identifier, then [payload]'s remaining bytes
     * ([payload]'s position is left where it was). Checks everything before writing anything.
     *
     * @throws com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException
     */
    fun encodeInto(
        out: WriteBuffer,
        delivery: Delivery,
        retain: Retain,
        topic: String,
        payload: ReadBuffer,
    ) {
        val payloadBytes = payload.remaining()
        writeHead(out, delivery, retain, topic, payloadBytes, payloadBytes)
        MqttText.writeBytes(out, payload)
    }

    /**
     * Writes everything but the payload, sized for a [payloadBytes]-byte payload that the caller
     * sends next (linked behind it, not copied).
     */
    fun encodeHeadInto(
        out: WriteBuffer,
        delivery: Delivery,
        retain: Retain,
        topic: String,
        payloadBytes: Int,
    ) = writeHead(out, delivery, retain, topic, payloadBytes, 0)

    private fun writeHead(
        out: WriteBuffer,
        delivery: Delivery,
        retain: Retain,
        topic: String,
        payloadBytes: Int,
        roomForPayload: Int,
    ) {
        val topicSize = topicSize(topic)
        val remaining = remainingLength(delivery, topicSize, payloadBytes)
        val total = MqttFrames.totalBytes(PacketType.Publish, remaining)
        MqttFrames.requireRoom(out, total - payloadBytes + roomForPayload)
        val first = (PacketType.Publish.nibble shl 4) or delivery.headerFlags() or (if (retain == Retain.Retained) 1 else 0)
        MqttFrames.writeHeader(out, first, remaining.toInt())
        MqttText.write(out, topic, topicSize)
        delivery.fold({}, { id, _ -> out.writeShort(id.value.toShort()) })
    }

    private fun topicSize(topic: String): Int {
        val size = MqttText.size(topic, WireField.TopicName, TextKind.TopicName)
        if (size == 0) {
            throw com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException(
                com.ditchoom.buffer.codec.test.lent.mqtt.EncodeRefusal
                    .InvalidText(WireField.TopicName, TextProblem.Empty),
            )
        }
        return size
    }

    private fun remainingLength(
        delivery: Delivery,
        topicSize: Int,
        payloadBytes: Int,
    ): Long = 2L + topicSize + delivery.fold({ 0 }, { _, _ -> 2 }) + payloadBytes

    private fun mismatch(
        frame: FixedHeader,
        consumed: Int,
    ): Nothing =
        throw MqttDecodeException(
            DecodeFailure.LengthMismatch(PacketType.Publish, WireField.TopicName, frame.remainingLength, consumed),
        )
}
