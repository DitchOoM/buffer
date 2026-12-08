@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.getUnsignedShort
import com.ditchoom.buffer.writeBytes
import kotlin.jvm.JvmInline

/**
 * The head of a 5.0 PUBLISH (§3.3): everything but the payload, located in the lent bytes and
 * checked (topic, identifier, every property), nothing copied. One `Long`. Every accessor takes
 * the same input, positioned at the packet's first byte, that [Mqtt5Publish.head] read.
 */
@JvmInline
value class Mqtt5PublishHead internal constructor(
    // bits 0-27 remaining length, 28-43 topic length, 44-59 packet id, 60-63 header flags
    private val bits: Long,
) {
    private val flags: Int get() = (bits ushr 60).toInt() and 0x0F
    private val remainingLength: Int get() = (bits and 0x0FFF_FFFF).toInt()
    private val headerBytes: Int get() = 1 + VariableByteInteger.size(remainingLength)

    val delivery: Delivery get() = Delivery.fromWire(flags, ((bits ushr 44) and 0xFFFF).toInt())

    val retain: Retain get() = if (flags and 1 != 0) Retain.Retained else Retain.NotRetained

    /** UTF-8 bytes of the topic name; 0 when the PUBLISH names its topic only by a [TopicAlias]. */
    val topicLength: Int get() = ((bits ushr 28) and 0xFFFF).toInt()

    @PublishedApi internal val topicOffset: Int get() = headerBytes + 2

    private val propertiesOffset: Int get() = topicOffset + topicLength + (if (flags and 0b0110 != 0) 2 else 0)

    /** The topic name as a string (empty for an aliased PUBLISH). Allocates the string. */
    fun topic(input: ReadBuffer): String = MqttText.read(input, input.position() + topicOffset, topicLength)

    /** Runs [block] with [input] narrowed to the topic name's bytes, then restores it. Allocates nothing. */
    inline fun <R> withTopic(
        input: ReadBuffer,
        block: (ReadBuffer) -> R,
    ): R = narrowed(input, topicOffset, topicLength, block)

    /** The Topic Alias, read from the lent properties. Allocates nothing. */
    fun topicAlias(input: ReadBuffer): TopicAlias {
        val alias = PropertyScan.find(input, input.position() + propertiesOffset, Prop.TOPIC_ALIAS)
        return if (alias < 0) TopicAlias.None else TopicAlias.wire(alias.toInt())
    }

    /** Every property, copied out of the lent bytes. [PublishProperties.None], shared, when there are none. */
    fun properties(input: ReadBuffer): PublishProperties {
        val at = input.position() + propertiesOffset
        if (input[at].toInt() == 0) return PublishProperties.None
        val sink = PublishProperties.Sink()
        PropertyReader.read(input, input.position() + headerBytes, at, input.position() + headerBytes + remainingLength, Host.Publish, sink)
        return sink.build()
    }

    /** Where the payload starts, counted from the packet's first byte. */
    fun payloadOffset(input: ReadBuffer): Int {
        val at = input.position() + propertiesOffset
        val read = VariableByteInteger.read(input, at, at + 4, WireField.PropertyLength)
        return propertiesOffset + VariableByteInteger.lengthOf(read) + VariableByteInteger.valueOf(read)
    }

    fun payloadLength(input: ReadBuffer): Int = headerBytes + remainingLength - payloadOffset(input)

    /** Runs [block] with [input] narrowed to the payload, which must be whole in [input], then restores it. */
    inline fun <R> withPayload(
        input: ReadBuffer,
        block: (ReadBuffer) -> R,
    ): R {
        val offset = payloadOffset(input)
        return narrowed(input, offset, payloadLength(input), block)
    }

    override fun toString(): String = "Mqtt5PublishHead($delivery, $retain, topic=$topicLength B)"

    internal companion object {
        fun of(
            flags: Int,
            packetId: Int,
            topicLength: Int,
            remainingLength: Int,
        ): Mqtt5PublishHead =
            Mqtt5PublishHead(
                remainingLength.toLong() or (topicLength.toLong() shl 28) or (packetId.toLong() shl 44) or (flags.toLong() shl 60),
            )
    }
}

/** Finds one property's scalar value in a block the reader has already validated. */
internal object PropertyScan {
    /** The value of [id] in the block at absolute [at], or -1 when absent. Allocates nothing. */
    fun find(
        input: ReadBuffer,
        at: Int,
        id: Int,
    ): Long {
        val lengthRead = VariableByteInteger.read(input, at, at + 4, WireField.PropertyLength)
        var i = at + VariableByteInteger.lengthOf(lengthRead)
        val end = i + VariableByteInteger.valueOf(lengthRead)
        while (i < end) {
            val p = input[i].toInt() and 0xFF
            i++
            when (Prop.kind(p)) {
                Prop.BYTE -> {
                    if (p == id) return (input[i].toInt() and 0xFF).toLong()
                    i += 1
                }
                Prop.TWO -> {
                    if (p == id) return input.getUnsignedShort(i).toLong()
                    i += 2
                }
                Prop.FOUR -> {
                    if (p == id) return input.getInt(i).toLong() and 0xFFFF_FFFFL
                    i += 4
                }
                Prop.VBI -> {
                    val r = VariableByteInteger.read(input, i, end, WireField.SubscriptionIdentifier)
                    if (p == id) return VariableByteInteger.valueOf(r).toLong()
                    i += VariableByteInteger.lengthOf(r)
                }
                Prop.PAIR -> {
                    i += 2 + input.getUnsignedShort(i).toInt()
                    i += 2 + input.getUnsignedShort(i).toInt()
                }
                else -> i += 2 + input.getUnsignedShort(i).toInt()
            }
        }
        return -1
    }
}

/** MQTT 5.0 PUBLISH (§3.3). */
object Mqtt5Publish {
    /**
     * How many bytes, from the packet's first byte, [head] needs. While [input] holds fewer, the
     * answer is the least that lets it say more; offer that many and ask again. The payload is
     * not counted, so it can be read in pieces.
     */
    fun headBytes(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Int {
        val start = input.position()
        val available = input.remaining()
        val topicAt = frame.headerBytes
        if (available < topicAt + 2) return topicAt + 2
        val propertiesAt = topicAt + 2 + input.getUnsignedShort(start + topicAt).toInt() + (if (frame.flags and 0b0110 != 0) 2 else 0)
        val read = VariableByteInteger.read(input, start + propertiesAt, start + available, WireField.PropertyLength)
        if (read < 0) return propertiesAt + (-read).toInt()
        return propertiesAt + VariableByteInteger.lengthOf(read) + VariableByteInteger.valueOf(read)
    }

    /**
     * The head of the PUBLISH at [input]'s position, which must hold [headBytes] bytes. Checks the
     * topic, the identifier and every property; copies nothing and does not move the position.
     *
     * @throws MqttDecodeException
     */
    fun head(
        input: ReadBuffer,
        frame: FixedHeader,
    ): Mqtt5PublishHead {
        val start = input.position()
        val flags = frame.flags
        val acknowledged = flags and 0b0110 != 0
        val topicAt = start + frame.headerBytes
        val bodyEnd = start + frame.totalBytes
        if (topicAt + 2 > bodyEnd) mismatch(frame, WireField.TopicName, 2)
        val topicLength = input.getUnsignedShort(topicAt).toInt()
        val fixed = 2 + topicLength + (if (acknowledged) 2 else 0)
        if (fixed >= frame.remainingLength + 1) mismatch(frame, WireField.PropertyLength, fixed + 1)
        MqttText.validate(input, topicAt + 2, topicLength, WireField.TopicName, TextKind.TopicName)
        var packetId = 0
        if (acknowledged) {
            packetId = input.getUnsignedShort(topicAt + 2 + topicLength).toInt()
            if (packetId == 0) throw MqttDecodeException(DecodeFailure.ZeroPacketId(PacketType.Publish))
        }
        val propertiesAt = topicAt + fixed
        PropertyReader.read(input, topicAt, propertiesAt, bodyEnd, Host.Publish, Discard)
        if (topicLength == 0 && PropertyScan.find(input, propertiesAt, Prop.TOPIC_ALIAS) < 0) {
            throw MqttDecodeException(DecodeFailure.TopicNameMissing)
        }
        return Mqtt5PublishHead.of(flags, packetId, topicLength, frame.remainingLength)
    }

    /** Bytes the whole PUBLISH takes. @throws MqttEncodeException */
    fun wireSize(
        delivery: Delivery,
        topic: String,
        properties: PublishProperties,
        payloadBytes: Int,
    ): Int {
        val topicSize = topicSize(topic, properties)
        val block = PropertyWriter.size { properties.write(this) }
        return MqttFrames.totalBytes(PacketType.Publish, remainingLength(delivery, topicSize, block, payloadBytes))
    }

    /**
     * Writes the whole PUBLISH, then [payload]'s remaining bytes ([payload]'s position is left
     * where it was). An empty [topic] needs a [TopicAlias] in [properties]. Checks everything before
     * writing anything.
     *
     * @throws MqttEncodeException
     */
    fun encodeInto(
        out: WriteBuffer,
        delivery: Delivery,
        retain: Retain,
        topic: String,
        properties: PublishProperties,
        payload: ReadBuffer,
    ) {
        val payloadBytes = payload.remaining()
        writeHead(out, delivery, retain, topic, properties, payloadBytes, payloadBytes)
        MqttText.writeBytes(out, payload)
    }

    /** Writes everything but the payload, sized for a [payloadBytes]-byte payload the caller sends next. */
    fun encodeHeadInto(
        out: WriteBuffer,
        delivery: Delivery,
        retain: Retain,
        topic: String,
        properties: PublishProperties,
        payloadBytes: Int,
    ) = writeHead(out, delivery, retain, topic, properties, payloadBytes, 0)

    private fun writeHead(
        out: WriteBuffer,
        delivery: Delivery,
        retain: Retain,
        topic: String,
        properties: PublishProperties,
        payloadBytes: Int,
        roomForPayload: Int,
    ) {
        val topicSize = topicSize(topic, properties)
        val block = if (properties === PublishProperties.None) 0 else PropertyWriter.size { properties.write(this) }
        val remaining = remainingLength(delivery, topicSize, block, payloadBytes)
        val total = MqttFrames.totalBytes(PacketType.Publish, remaining)
        MqttFrames.requireRoom(out, total - payloadBytes + roomForPayload)
        val first = (PacketType.Publish.nibble shl 4) or delivery.headerFlags() or (if (retain == Retain.Retained) 1 else 0)
        MqttFrames.writeHeader(out, first, remaining.toInt())
        MqttText.write(out, topic, topicSize)
        delivery.fold({}, { id, _ -> out.writeShort(id.value.toShort()) })
        if (block == 0) out.writeByte(0) else PropertyWriter.write(out, block) { properties.write(this) }
    }

    private fun topicSize(
        topic: String,
        properties: PublishProperties,
    ): Int {
        val size = MqttText.size(topic, WireField.TopicName, TextKind.TopicName)
        if (size == 0 && properties.topicAlias == TopicAlias.None) {
            throw MqttEncodeException(EncodeRefusal.InvalidText(WireField.TopicName, TextProblem.Empty))
        }
        return size
    }

    private fun remainingLength(
        delivery: Delivery,
        topicSize: Int,
        block: Int,
        payloadBytes: Int,
    ): Long = 2L + topicSize + delivery.fold({ 0 }, { _, _ -> 2 }) + PropertyWriter.blockBytes(block) + payloadBytes

    private fun mismatch(
        frame: FixedHeader,
        field: WireField,
        consumed: Int,
    ): Nothing = throw MqttDecodeException(DecodeFailure.LengthMismatch(PacketType.Publish, field, frame.remainingLength, consumed))
}
