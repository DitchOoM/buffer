@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311AckKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311ConnAck
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Connect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311EmptyKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Publish
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311SubAck
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Subscribe
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Unsubscribe
import com.ditchoom.buffer.codec.test.lent.mqtt.ConnectReturnCode
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.KeepAlive
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Ack
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Credentials
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Empty
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Will
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttCodecInternals
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttFrames
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.ProtocolVersion
import com.ditchoom.buffer.codec.test.lent.mqtt.QoS
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionPresent
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionStart
import com.ditchoom.buffer.codec.test.lent.mqtt.SubAckReturnCode
import com.ditchoom.buffer.codec.test.lent.mqtt.bufferOf
import com.ditchoom.buffer.codec.test.lent.mqtt.encoded
import com.ditchoom.buffer.codec.test.lent.mqtt.remainingBytes
import com.ditchoom.buffer.codec.test.lent.mqtt.toHex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311ConnAck as OracleConnAck
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Connect as OracleConnect
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Publish as OraclePublish
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311SubAck as OracleSubAck
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Subscribe as OracleSubscribe
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Subscription as OracleSubscription
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Unsubscribe as OracleUnsubscribe

/** Every MQTT 3.1.1 packet type through the generated codecs against the hand-written 3.1.1 oracle. */
class Mqtt311ParityTest {
    @Test
    fun everySampleRoundTripsByteForByte() {
        val types = sortedMapOf<Int, Int>()
        for (sample in samples()) {
            assertEquals(sample.toHex(), oracleReencode(sample).toHex(), "the oracle's own sample")
            assertEquals(sample.toHex(), generatedReencode(sample).toHex(), "type ${(sample[0].toInt() and 0xFF) ushr 4}")
            types.merge((sample[0].toInt() and 0xFF) ushr 4, 1, Int::plus)
        }
        println("mqtt311 round trips by type: $types")
        assertEquals((1..14).toSet(), types.keys, "a 3.1.1 type has no sample")
    }

    @Test
    fun peekAgreesOnEveryFirstByte() {
        for (first in 0 until 256) {
            for (tail in listOf(byteArrayOf(0), byteArrayOf(2, 0, 1), byteArrayOf(0x80.toByte()), byteArrayOf(-1, -1, -1, -1, 0x7F))) {
                val bytes = byteArrayOf(first.toByte()) + tail
                assertEquals(oraclePeek(bytes), generatedPeek(bytes), "first byte 0x${first.toString(16)}")
            }
        }
    }

    @Test
    fun mutatedPacketsGetTheSameOutcome() {
        val seeds = samples()
        val counts = sortedMapOf<Int, Int>()
        val tolerated = sortedMapOf<String, Int>()
        val mismatches = ArrayList<String>()
        for (seed in 0 until 40_000) {
            val input = Mqtt5ControlParityTest.mutate(Random(seed), seeds)
            val o = outcome(input) { oracleReencode(it) }
            val g = outcome(input) { oracleReencode(generatedReencode(it)) }
            if (input.isNotEmpty()) counts.merge((input[0].toInt() and 0xFF) ushr 4, 1, Int::plus)
            if (o == g) continue
            val type = (input[0].toInt() and 0xFF) ushr 4
            val d = difference(type, o, g)
            if (d !=
                null
            ) {
                tolerated.merge("type $type: $d", 1, Int::plus)
            } else {
                mismatches +=
                    "seed $seed ${input.toHex()}: oracle $o, generated $g"
            }
        }
        println("mqtt311 fuzz: by type $counts; tolerated differences $tolerated")
        if (mismatches.isNotEmpty()) fail("${mismatches.size} mismatches:\n" + mismatches.take(30).joinToString("\n"))
        assertTrue(counts.values.sum() > 0)
    }

    private fun difference(
        type: Int,
        oracle: String,
        generated: String,
    ): String? {
        if (!oracle.startsWith("fail ") || !generated.startsWith("fail ")) return null
        val o = oracle.removePrefix("fail ").substringBefore('(')
        val g = generated.removePrefix("fail ").substringBefore('(')
        return when {
            g == "LengthMismatch" && o != "LengthMismatch" -> "bounds first"
            g == "LengthMismatch" && o == "LengthMismatch" -> "length named elsewhere"
            // the CONNACK and ack oracles refuse a body of the wrong length before reading it
            (type == 2 || type in ACKS) && o == "LengthMismatch" -> "fixed length first"
            else -> null
        }
    }

    private fun outcome(
        bytes: ByteArray,
        decode: (ByteArray) -> ByteArray,
    ): String {
        val peek = oraclePeek(bytes)
        if (peek != generatedPeek(bytes)) return "peek ${generatedPeek(bytes)}"
        if (!peek.startsWith("ready")) return peek
        return try {
            "ok " + decode(bytes.copyOf(peek.removePrefix("ready ").toInt())).toHex()
        } catch (e: MqttDecodeException) {
            "fail ${e.failure}"
        }
    }

    private fun oraclePeek(bytes: ByteArray): String =
        try {
            MqttFrames.peek(bufferOf(bytes), ProtocolVersion.V311, LIMIT).fold({ "ready ${it.totalBytes}" }, { "need $it" })
        } catch (e: MqttDecodeException) {
            "fail ${e.failure}"
        }

    private fun generatedPeek(bytes: ByteArray): String =
        try {
            Mqtt311Frames.peek(bufferOf(bytes), LIMIT).fold({ "ready ${it.totalBytes}" }, { "need $it" })
        } catch (e: MqttDecodeException) {
            "fail ${e.failure}"
        }

    companion object {
        private val ACKS = setOf(4, 5, 6, 7, 11)

        fun samples(): List<ByteArray> {
            val id = PacketId.of(7)
            val payload = byteArrayOf(1, 2, 3)
            val connects =
                listOf(
                    OracleConnect("client-1"),
                    OracleConnect("").withKeepAlive(KeepAlive.seconds(0)).withSessionStart(SessionStart.Resume),
                    OracleConnect("c").withWill(Mqtt311Will.Message("will/t", bufferOf(payload), QoS.AtLeastOnce, Retain.Retained)),
                    OracleConnect("c").withCredentials(Mqtt311Credentials.Username("user")),
                    OracleConnect("c").withCredentials(Mqtt311Credentials.UsernameAndPassword("user", bufferOf(payload))),
                    OracleConnect("ü-中")
                        .withWill(Mqtt311Will.Message("w", bufferOf(ByteArray(0)), QoS.ExactlyOnce, Retain.NotRetained))
                        .withCredentials(Mqtt311Credentials.UsernameAndPassword("", bufferOf(ByteArray(0)))),
                ).map { c -> encoded(c.wireSize()) { c.encodeInto(it) } }
            val connAcks =
                listOf(
                    OracleConnAck.accepted(SessionPresent.Present),
                    OracleConnAck.accepted(SessionPresent.Absent),
                    OracleConnAck.refused(ConnectReturnCode.NotAuthorized),
                ).map { c -> encoded(OracleConnAck.WIRE_SIZE) { c.encodeInto(it) } }
            val publishes =
                listOf(
                    Triple(Delivery.AtMostOnce, Retain.NotRetained, "a/b"),
                    Triple(Delivery.atLeastOnce(id), Retain.Retained, "a/ü"),
                    Triple(Delivery.exactlyOnce(id).redelivered(), Retain.NotRetained, "x"),
                ).map { (d, r, t) ->
                    encoded(OraclePublish.wireSize(d, t, payload.size)) { OraclePublish.encodeInto(it, d, r, t, bufferOf(payload)) }
                }
            val acks = Mqtt311Ack.entries.map { k -> encoded(Mqtt311Ack.WIRE_SIZE) { k.encodeInto(it, id) } }
            val subscribe =
                OracleSubscribe(id, listOf(OracleSubscription("a/+/c", QoS.AtMostOnce), OracleSubscription("#", QoS.ExactlyOnce)))
            val subAck = OracleSubAck(id, listOf(SubAckReturnCode.granted(QoS.AtLeastOnce), SubAckReturnCode.Failure))
            val unsubscribe = OracleUnsubscribe(id, listOf("a/b", "+/x/#"))
            val empties = Mqtt311Empty.entries.map { k -> encoded(Mqtt311Empty.WIRE_SIZE) { k.encodeInto(it) } }
            return connects + connAcks + publishes + acks + empties +
                encoded(subscribe.wireSize()) { subscribe.encodeInto(it) } +
                encoded(subAck.wireSize()) { subAck.encodeInto(it) } +
                encoded(unsubscribe.wireSize()) { unsubscribe.encodeInto(it) }
        }

        private operator fun List<ByteArray>.plus(b: ByteArray): List<ByteArray> = this + listOf(b)

        fun oracleReencode(bytes: ByteArray): ByteArray {
            val input = bufferOf(bytes)
            val frame = MqttFrames.peek(input, ProtocolVersion.V311, LIMIT).fold({ it }, { fail("needs $it") })
            return when (frame.type.nibble) {
                1 -> OracleConnect.decode(input, frame).let { c -> encoded(c.wireSize()) { c.encodeInto(it) } }
                2 -> OracleConnAck.decode(input, frame).let { c -> encoded(OracleConnAck.WIRE_SIZE) { c.encodeInto(it) } }
                3 -> {
                    val h = OraclePublish.head(input, frame)
                    val topic = h.topic(input)
                    val payload = h.withPayload(input) { it.remainingBytes() }
                    encoded(OraclePublish.wireSize(h.delivery, topic, payload.size)) {
                        OraclePublish.encodeInto(it, h.delivery, h.retain, topic, bufferOf(payload))
                    }
                }
                4, 5, 6, 7, 11 -> {
                    val k = Mqtt311Ack.entries.first { it.type == frame.type }
                    val id = k.decode(input, frame)
                    encoded(Mqtt311Ack.WIRE_SIZE) { k.encodeInto(it, id) }
                }
                8 -> OracleSubscribe.decode(input, frame).let { c -> encoded(c.wireSize()) { c.encodeInto(it) } }
                9 -> OracleSubAck.decode(input, frame).let { c -> encoded(c.wireSize()) { c.encodeInto(it) } }
                10 -> OracleUnsubscribe.decode(input, frame).let { c -> encoded(c.wireSize()) { c.encodeInto(it) } }
                else -> {
                    val k = Mqtt311Empty.entries.first { it.type == frame.type }
                    k.check(frame)
                    encoded(Mqtt311Empty.WIRE_SIZE) { k.encodeInto(it) }
                }
            }
        }

        fun generatedReencode(bytes: ByteArray): ByteArray {
            val input = bufferOf(bytes)
            val frame = Mqtt311Frames.peek(input, LIMIT).fold({ it }, { fail("needs $it") })
            val out =
                when (frame.typeNibble) {
                    1 -> {
                        val h = Mqtt311Connect.head(input, frame)
                        val clientId = h.clientId(input)
                        val willTopic = h.willTopic(input)
                        val willPayload = h.willPayload(input)
                        val username = h.username(input)
                        val password = h.password(input)
                        encoded(Mqtt311Connect.wireSize(h.flags, clientId, willTopic, willPayload, username, password)) {
                            Mqtt311Connect.encodeInto(
                                it,
                                h.protocolNameLength,
                                h.protocolName(input),
                                h.level,
                                h.flags,
                                h.keepAlive(input),
                                clientId,
                                willTopic,
                                willPayload,
                                username,
                                password,
                            )
                        }
                    }
                    2 -> Mqtt311ConnAck.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    3 -> {
                        val h = Mqtt311Publish.head(input, frame)
                        val topic = h.topic(input)
                        val payload = h.withPayload(input) { it.remainingBytes() }
                        encoded(Mqtt311Publish.wireSize(h.delivery, topic, payload.size)) {
                            Mqtt311Publish.encodeInto(it, h.delivery, h.retain, topic, bufferOf(payload))
                        }
                    }
                    4, 5, 6, 7, 11 -> {
                        val k = Mqtt311AckKind.entries.first { it.type.nibble == frame.typeNibble }
                        val ack = k.decode(input, frame)
                        encoded(k.wireSize()) { k.encodeInto(it, ack.packetId) }
                    }
                    8 -> {
                        val h = Mqtt311Subscribe.head(input, frame)
                        val subscriptions = h.subscriptions(input)
                        encoded(Mqtt311Subscribe.wireSize(subscriptions)) { Mqtt311Subscribe.encodeInto(it, h.packetId, subscriptions) }
                    }
                    9 -> Mqtt311SubAck.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    10 -> Mqtt311Unsubscribe.decode(input, frame).let { v -> encoded(v.wireSize()) { v.encodeInto(it) } }
                    else -> {
                        val k = Mqtt311EmptyKind.entries.first { it.type.nibble == frame.typeNibble }
                        k.decode(input, frame)
                        encoded(k.wireSize()) { k.encodeInto(it) }
                    }
                }
            check(input.position() == 0) { "moved the position" }
            return out
        }
    }
}
