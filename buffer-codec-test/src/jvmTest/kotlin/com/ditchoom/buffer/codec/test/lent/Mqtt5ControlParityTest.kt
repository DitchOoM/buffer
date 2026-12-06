package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Auth
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5ConnAck
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Connect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Disconnect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PingKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PubAckKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PubRelKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Publish
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5SubAck
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Subscribe
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5UnsubAck
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Unsubscribe
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Samples
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttFrames
import com.ditchoom.buffer.codec.test.lent.mqtt.ProtocolVersion
import com.ditchoom.buffer.codec.test.lent.mqtt.bufferOf
import com.ditchoom.buffer.codec.test.lent.mqtt.decodeAny
import com.ditchoom.buffer.codec.test.lent.mqtt.encodeAny
import com.ditchoom.buffer.codec.test.lent.mqtt.encoded
import com.ditchoom.buffer.codec.test.lent.mqtt.remainingBytes
import com.ditchoom.buffer.codec.test.lent.mqtt.toHex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every MQTT 5.0 packet type through the generated codecs against the hand-written oracle: each
 * oracle-encoded sample decodes and re-encodes to the same bytes; peek agrees on every first byte;
 * mutated packets get the same outcome, where the one allowed difference is the generated head
 * naming a length fault where the oracle, reading field by field, met another fault first.
 */
class Mqtt5ControlParityTest {
    @Test
    fun everySampleRoundTripsByteForByte() {
        val types = HashMap<Int, Int>()
        for (sample in Mqtt5Samples.all()) {
            val again = generatedReencode(sample)
            assertEquals(sample.toHex(), again.toHex(), "type ${(sample[0].toInt() and 0xFF) ushr 4}")
            types.merge((sample[0].toInt() and 0xFF) ushr 4, 1, Int::plus)
        }
        println("mqtt5 round trips by type: ${types.toSortedMap()}")
        assertEquals((1..15).toSet(), types.keys, "a 5.0 type has no sample")
    }

    @Test
    fun peekAgreesOnEveryFirstByte() {
        for (first in 0 until 256) {
            for (tail in listOf(
                byteArrayOf(0),
                byteArrayOf(2, 0, 1),
                byteArrayOf(0x80.toByte()),
                byteArrayOf(0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0x7F),
            )) {
                val bytes = byteArrayOf(first.toByte()) + tail
                assertEquals(oraclePeek(bytes), generatedPeek(bytes), "first byte 0x${first.toString(16)} ${bytes.toHex()}")
            }
        }
    }

    @Test
    fun mutatedPacketsGetTheSameOutcome() {
        val seeds = Mqtt5Samples.all().filter { it.size < 2048 }
        var compared = 0
        val counts = sortedMapOf<Int, Int>()
        val mismatches = ArrayList<String>()
        val categories = sortedMapOf<String, Int>()
        for (seed in 0 until 40_000) {
            val r = Random(seed)
            val input = mutate(r, seeds)
            val o = oracle(input)
            val g = generated(input)
            compared++
            if (input.isNotEmpty()) counts.merge((input[0].toInt() and 0xFF) ushr 4, 1, Int::plus)
            if (o == g) continue
            val type = (input[0].toInt() and 0xFF) ushr 4
            val difference = difference(type, o, g)
            if (difference != null) {
                categories.merge("type $type: $difference", 1, Int::plus)
                continue
            }
            mismatches += "seed $seed ${input.toHex()}: oracle $o, generated $g"
        }
        println("mqtt5 fuzz: $compared compared by type $counts; tolerated differences $categories")
        if (mismatches.isNotEmpty()) fail("${mismatches.size} mismatches:\n" + mismatches.take(30).joinToString("\n"))
        assertTrue(compared > 0)
    }

    /**
     * The differences tolerated between two refusals, by name, or null. Never a refusal against a decode,
     * nor two different decodes.
     */
    private fun difference(
        type: Int,
        oracle: String,
        generated: String,
    ): String? {
        if (!oracle.startsWith("fail ") || !generated.startsWith("fail ")) return null
        val o = oracle.removePrefix("fail ").substringBefore('(')
        val g = generated.removePrefix("fail ").substringBefore('(')
        return when {
            // the generated head checks every bound before any content; the oracle reads field by field
            g == "LengthMismatch" && o != "LengthMismatch" -> "bounds first"
            // both name a short body, at a different field or offset (the oracle reads the protocol name byte by byte)
            g == "LengthMismatch" && o == "LengthMismatch" -> "length named elsewhere"
            // the CONNACK oracle refuses a body under 3 bytes before reading it; the generated codec reads the flags first
            type == 2 && o == "LengthMismatch" -> "CONNACK minimum first"
            // the CONNACK oracle checks session-present-on-refusal before the properties; the owned hook runs after
            type == 2 && o == "SessionPresentOnRefusal" -> "CONNACK hook last"
            else -> null
        }
    }

    private fun oraclePeek(bytes: ByteArray): String =
        try {
            MqttFrames.peek(bufferOf(bytes), ProtocolVersion.V5, LIMIT).fold({ "ready ${it.totalBytes}" }, { "need $it" })
        } catch (e: MqttDecodeException) {
            "fail ${e.failure}"
        }

    private fun generatedPeek(bytes: ByteArray): String =
        try {
            Mqtt5Frames.peek(bufferOf(bytes), LIMIT).fold({ "ready ${it.totalBytes}" }, { "need $it" })
        } catch (e: MqttDecodeException) {
            "fail ${e.failure}"
        }

    /** The oracle's answer: need, its typed failure, or its canonical re-encoding. */
    private fun oracle(bytes: ByteArray): String {
        val peek = oraclePeek(bytes)
        if (!peek.startsWith("ready")) return peek
        val whole = bytes.copyOf(peek.removePrefix("ready ").toInt())
        return try {
            "ok " + encodeAny(decodeAny(whole)).toHex()
        } catch (e: MqttDecodeException) {
            "fail ${e.failure}"
        }
    }

    /** The generated codecs' answer, its re-encoding put through the oracle so both say the same canonical bytes. */
    private fun generated(bytes: ByteArray): String {
        val peek = generatedPeek(bytes)
        if (!peek.startsWith("ready")) return peek
        val whole = bytes.copyOf(peek.removePrefix("ready ").toInt())
        val again =
            try {
                generatedReencode(whole)
            } catch (e: MqttDecodeException) {
                return "fail ${e.failure}"
            }
        return "ok " + encodeAny(decodeAny(again)).toHex()
    }

    companion object {
        /** Decodes the one whole packet in [bytes] with the generated codec of its type, reads every field, and encodes it again. */
        fun generatedReencode(bytes: ByteArray): ByteArray {
            val input = bufferOf(bytes)
            val frame = Mqtt5Frames.peek(input, LIMIT).fold({ it }, { fail("needs $it") })
            val out =
                when (frame.typeNibble) {
                    1 -> {
                        val h = Mqtt5Connect.head(input, frame)
                        val properties = h.properties(input)
                        val clientId = h.clientId(input)
                        val willProperties = h.willProperties(input)
                        val willTopic = h.willTopic(input)
                        val willPayload = h.willPayload(input)
                        val username = h.username(input)
                        val password = h.password(input)
                        encoded(
                            Mqtt5Connect.wireSize(
                                h.flags,
                                properties,
                                clientId,
                                willProperties,
                                willTopic,
                                willPayload,
                                username,
                                password,
                            ),
                        ) {
                            Mqtt5Connect.encodeInto(
                                it,
                                h.protocolNameLength,
                                h.protocolName(input),
                                h.level,
                                h.flags,
                                h.keepAlive(input),
                                properties,
                                clientId,
                                willProperties,
                                willTopic,
                                willPayload,
                                username,
                                password,
                            )
                        }
                    }
                    2 -> Mqtt5ConnAck.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    3 -> {
                        val head = Mqtt5Publish.head(input, frame)
                        val topic = head.topic(input)
                        val properties = head.properties(input)
                        val payload = head.withPayload(input) { it.remainingBytes() }
                        encoded(Mqtt5Publish.wireSize(head.delivery, topic, properties, payload.size)) {
                            Mqtt5Publish.encodeInto(it, head.delivery, head.retain, topic, properties, bufferOf(payload))
                        }
                    }
                    4, 5 -> {
                        val kind = if (frame.typeNibble == 4) Mqtt5PubAckKind.PubAck else Mqtt5PubAckKind.PubRec
                        val ack = kind.decode(input, frame)
                        val properties = kind.properties(input, frame)
                        encoded(kind.wireSize(ack.reason, properties)) { kind.encodeInto(it, ack.packetId, ack.reason, properties) }
                    }
                    6, 7 -> {
                        val kind = if (frame.typeNibble == 6) Mqtt5PubRelKind.PubRel else Mqtt5PubRelKind.PubComp
                        val ack = kind.decode(input, frame)
                        val properties = kind.properties(input, frame)
                        encoded(kind.wireSize(ack.reason, properties)) { kind.encodeInto(it, ack.packetId, ack.reason, properties) }
                    }
                    8 -> {
                        val h = Mqtt5Subscribe.head(input, frame)
                        val properties = h.properties(input)
                        val subscriptions = h.subscriptions(input)
                        encoded(Mqtt5Subscribe.wireSize(properties, subscriptions)) {
                            Mqtt5Subscribe.encodeInto(it, h.packetId, properties, subscriptions)
                        }
                    }
                    9 -> Mqtt5SubAck.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    10 -> Mqtt5Unsubscribe.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    11 -> Mqtt5UnsubAck.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    12, 13 -> {
                        val kind = if (frame.typeNibble == 12) Mqtt5PingKind.PingReq else Mqtt5PingKind.PingResp
                        kind.decode(input, frame)
                        encoded(kind.wireSize()) { kind.encodeInto(it) }
                    }
                    14 -> Mqtt5Disconnect.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    15 -> Mqtt5Auth.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    else -> fail("type ${frame.typeNibble}")
                }
            check(input.position() == 0) { "moved the position" }
            return out
        }

        fun mutate(
            random: Random,
            seeds: List<ByteArray>,
        ): ByteArray {
            var b = seeds[random.nextInt(seeds.size)].copyOf()
            repeat(random.nextInt(1, 4)) {
                b =
                    when (random.nextInt(6)) {
                        0 -> b.also { if (it.isNotEmpty()) it[random.nextInt(it.size)] = random.nextInt(256).toByte() }
                        1 ->
                            b.also {
                                if (it.isNotEmpty()) {
                                    it[random.nextInt(it.size)] =
                                        (it[random.nextInt(it.size)].toInt() xor (1 shl random.nextInt(8))).toByte()
                                }
                            }
                        2 -> if (b.isEmpty()) b else b.copyOf(random.nextInt(b.size))
                        3 -> {
                            val at = random.nextInt(b.size + 1)
                            b.copyOfRange(0, at) + byteArrayOf(random.nextInt(256).toByte()) + b.copyOfRange(at, b.size)
                        }
                        4 ->
                            if (b.size <
                                2
                            ) {
                                b
                            } else {
                                random.nextInt(b.size).let { at -> b.copyOfRange(0, at) + b.copyOfRange(at + 1, b.size) }
                            }
                        else -> b.also { if (it.size > 1) it[1] = (it.size - 2 + random.nextInt(-2, 3)).toByte() }
                    }
            }
            return b
        }
    }
}
