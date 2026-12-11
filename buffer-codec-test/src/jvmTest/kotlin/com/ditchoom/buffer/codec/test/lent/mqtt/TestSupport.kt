package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.writeBytes
import kotlin.test.assertContentEquals
import kotlin.test.fail

fun hex(s: String): ByteArray {
    val clean = s.filter { !it.isWhitespace() }
    return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

fun ByteArray.toHex(): String = joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

fun bufferOf(bytes: ByteArray): PlatformBuffer {
    val b = BufferFactory.Default.allocate((maxOf(bytes.size, 1)).bytes)
    b.writeBytes(bytes)
    b.resetForRead()
    b.setLimit(bytes.size)
    return b
}

fun bytesOf(text: String): ReadBuffer = bufferOf(text.encodeToByteArray())

fun ReadBuffer.remainingBytes(): ByteArray {
    val p = position()
    val out = readByteArray(remaining())
    position(p)
    return out
}

/** Encodes with [write] into a buffer of exactly [size] bytes and answers the bytes; fails if size and write disagree. */
fun encoded(
    size: Int,
    write: (PlatformBuffer) -> Unit,
): ByteArray {
    val out = BufferFactory.Default.allocate(size.bytes)
    write(out)
    if (out.position() != size) fail("wireSize $size but wrote ${out.position()}")
    out.resetForRead()
    return out.readByteArray(size)
}

/** A PUBLISH as the decoder sees it, for field assertions. */
class PublishView(
    val delivery: Delivery,
    val retain: Retain,
    val topic: String,
    val properties: PublishProperties,
    val payload: ByteArray,
)

/** Peeks the one whole packet in [bytes] and decodes it with the decoder for its type. */
fun decodeAny(bytes: ByteArray): Any {
    val input = bufferOf(bytes)
    val frame =
        MqttFrames
            .peek(
                input,
                ProtocolVersion.V5,
                Int.MAX_VALUE,
            ).fold({ it }, { fail("needs $it of ${bytes.size}: ${bytes.toHex()}") })
    if (frame.totalBytes != bytes.size) fail("frame ${frame.totalBytes} != ${bytes.size}")
    val decoded = decodeAt(input, frame)
    if (input.position() != 0) fail("decoder moved the position")
    return decoded
}

fun decodeAt(
    input: ReadBuffer,
    frame: FixedHeader,
): Any =
    when (frame.type) {
        PacketType.Connect -> Mqtt5Connect.decode(input, frame)
        PacketType.ConnAck -> Mqtt5ConnAck.decode(input, frame)
        PacketType.Publish -> {
            val head = Mqtt5Publish.head(input, frame)
            PublishView(
                head.delivery,
                head.retain,
                head.topic(input),
                head.properties(input),
                head.withPayload(input) { it.remainingBytes() },
            )
        }
        PacketType.PubAck ->
            AckView(
                Mqtt5PubAckKind.PubAck,
                Mqtt5PubAckKind.PubAck.decode(input, frame),
                Mqtt5PubAckKind.PubAck.properties(input, frame),
            )
        PacketType.PubRec ->
            AckView(
                Mqtt5PubAckKind.PubRec,
                Mqtt5PubAckKind.PubRec.decode(input, frame),
                Mqtt5PubAckKind.PubRec.properties(input, frame),
            )
        PacketType.PubRel ->
            RelView(
                Mqtt5PubRelKind.PubRel,
                Mqtt5PubRelKind.PubRel.decode(input, frame),
                Mqtt5PubRelKind.PubRel.properties(input, frame),
            )
        PacketType.PubComp ->
            RelView(
                Mqtt5PubRelKind.PubComp,
                Mqtt5PubRelKind.PubComp.decode(input, frame),
                Mqtt5PubRelKind.PubComp.properties(input, frame),
            )
        PacketType.Subscribe -> Mqtt5Subscribe.decode(input, frame)
        PacketType.SubAck -> Mqtt5SubAck.decode(input, frame)
        PacketType.Unsubscribe -> Mqtt5Unsubscribe.decode(input, frame)
        PacketType.UnsubAck -> Mqtt5UnsubAck.decode(input, frame)
        PacketType.PingReq -> Mqtt5Empty.PingReq.also { it.check(frame) }
        PacketType.PingResp -> Mqtt5Empty.PingResp.also { it.check(frame) }
        PacketType.Disconnect -> Mqtt5Disconnect.decode(input, frame)
        PacketType.Auth -> Mqtt5Auth.decode(input, frame)
    }

class AckView(
    val kind: Mqtt5PubAckKind,
    val ack: Mqtt5PublishAck,
    val properties: AckProperties,
)

class RelView(
    val kind: Mqtt5PubRelKind,
    val ack: Mqtt5PublishRelease,
    val properties: AckProperties,
)

/** The canonical bytes of a decoded packet. */
fun encodeAny(packet: Any): ByteArray =
    when (packet) {
        is Mqtt5Connect -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        is Mqtt5ConnAck -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        is PublishView -> {
            val payload = bufferOf(packet.payload)
            encoded(Mqtt5Publish.wireSize(packet.delivery, packet.topic, packet.properties, packet.payload.size)) {
                Mqtt5Publish.encodeInto(it, packet.delivery, packet.retain, packet.topic, packet.properties, payload)
            }
        }
        is AckView ->
            encoded(packet.kind.wireSize(packet.ack.reason, packet.properties)) {
                packet.kind.encodeInto(it, packet.ack.packetId, packet.ack.reason, packet.properties)
            }
        is RelView ->
            encoded(packet.kind.wireSize(packet.ack.reason, packet.properties)) {
                packet.kind.encodeInto(it, packet.ack.packetId, packet.ack.reason, packet.properties)
            }
        is Mqtt5Subscribe -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        is Mqtt5SubAck -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        is Mqtt5Unsubscribe -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        is Mqtt5UnsubAck -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        is Mqtt5Empty -> encoded(Mqtt5Empty.WIRE_SIZE) { packet.encodeInto(it) }
        is Mqtt5Disconnect -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        is Mqtt5Auth -> encoded(packet.wireSize()) { packet.encodeInto(it) }
        else -> fail("not a packet: $packet")
    }

/** decode(bytes) re-encodes to exactly [bytes], and that is stable. Answers the decoded packet. */
fun assertCanonical(bytes: ByteArray): Any {
    val decoded = decodeAny(bytes)
    val again = encodeAny(decoded)
    assertContentEquals(bytes, again, "re-encode of ${bytes.toHex()} gave ${again.toHex()}")
    return decoded
}

fun publishBytes(
    delivery: Delivery,
    retain: Retain,
    topic: String,
    properties: PublishProperties,
    payload: ByteArray,
): ByteArray {
    val p = bufferOf(payload)
    return encoded(Mqtt5Publish.wireSize(delivery, topic, properties, payload.size)) {
        Mqtt5Publish.encodeInto(it, delivery, retain, topic, properties, p)
    }
}
