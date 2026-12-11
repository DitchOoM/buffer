package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PubAckKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Publish
import com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Samples
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttEncodeException
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttFrames
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.ProtocolVersion
import com.ditchoom.buffer.codec.test.lent.mqtt.ReasonCode
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.TopicAlias
import com.ditchoom.buffer.codec.test.lent.mqtt.UserProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.bufferOf
import com.ditchoom.buffer.codec.test.lent.mqtt.bytesOf
import com.ditchoom.buffer.codec.test.lent.mqtt.hex
import com.ditchoom.buffer.codec.test.lent.mqtt.toHex
import com.ditchoom.buffer.readString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import com.ditchoom.buffer.codec.test.lent.gen.AckProperties as GenAckProperties
import com.ditchoom.buffer.codec.test.lent.gen.PublishProperties as GenPublishProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.AckProperties as OracleAckProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5PubAckKind as OracleAckKind
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Publish as OraclePublish
import com.ditchoom.buffer.codec.test.lent.mqtt.PublishProperties as OraclePublishProperties

/** The generated MQTT 5.0 codecs against the hand-written ones: same values, same bytes, same failures. */
class LentParityTest {
    private val samples: List<ByteArray> =
        Mqtt5Samples.all().filter { (it[0].toInt() and 0xFF) ushr 4 in generatedTypes } +
            Mqtt5SeedCorpus.packets.map { hex(it) }.filter { (it[0].toInt() and 0xFF) ushr 4 in generatedTypes }

    @Test
    fun everySampleDecodesToTheSameValuesAndReencodesToTheSameBytes() {
        assertTrue(samples.size > 20, "only ${samples.size} samples")
        for (bytes in samples) {
            val oracle = oracleOutcome(bytes)
            assertTrue(oracle.endsWith(bytes.toHex()), "oracle is not canonical for ${bytes.toHex()}: $oracle")
            assertEquals(oracle, generatedOutcome(bytes), bytes.toHex())
        }
    }

    @Test
    fun everySplitOffsetAsksForTheSameBytes() {
        for (bytes in samples) {
            for (n in 0..bytes.size) {
                val cut = bytes.copyOf(n)
                assertEquals(oracleOutcome(cut), generatedOutcome(cut), "first $n of ${bytes.toHex()}")
                val oracleInput = bufferOf(cut)
                val genInput = bufferOf(cut)
                if (oracleInput.firstNibble() != 3) continue
                val oracleHead =
                    MqttFrames.peekHeader(oracleInput, ProtocolVersion.V5, LIMIT).fold(
                        { "head ${OraclePublish.headBytes(oracleInput, it)}" },
                        { "need $it" },
                    )
                val genHead =
                    Mqtt5Frames.peekHeader(genInput, LIMIT).fold(
                        { "head ${Mqtt5Publish.headBytes(genInput, it)}" },
                        { "need $it" },
                    )
                assertEquals(oracleHead, genHead, "headBytes at $n of ${bytes.toHex()}")
            }
        }
    }

    @Test
    fun aFrameLargerThanTheLimitIsRefusedFromItsHeader() {
        val bytes = hex("30 ff ff 03")
        val oracle =
            try {
                MqttFrames.peekHeader(bufferOf(bytes), ProtocolVersion.V5, 1024).toString()
            } catch (e: com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException) {
                "fail ${e.failure}"
            }
        assertTrue(oracle.startsWith("fail"), oracle)
        assertEquals(oracle, generatedFailure(bytes, 1024))
    }

    private fun generatedFailure(
        bytes: ByteArray,
        limit: Int,
    ): String =
        try {
            Mqtt5Frames.peekHeader(bufferOf(bytes), limit).toString()
        } catch (e: com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException) {
            "fail ${e.failure}"
        }

    @Test
    fun encodeRefusalsMatchAndWriteNothing() {
        val d = Delivery.atLeastOnce(PacketId.of(1))
        val oracleCases =
            listOf<(com.ditchoom.buffer.PlatformBuffer) -> Unit>(
                { OraclePublish.encodeInto(it, d, Retain.NotRetained, "a/+", OraclePublishProperties.None, bufferOf(ByteArray(1))) },
                { OraclePublish.encodeInto(it, d, Retain.NotRetained, "a\u0000", OraclePublishProperties.None, bufferOf(ByteArray(1))) },
                { OraclePublish.encodeInto(it, d, Retain.NotRetained, "", OraclePublishProperties.None, bufferOf(ByteArray(1))) },
                { OraclePublish.encodeInto(it, d, Retain.NotRetained, "a\uD800", OraclePublishProperties.None, bufferOf(ByteArray(1))) },
                { OraclePublish.encodeInto(it, d, Retain.NotRetained, "a/b", OraclePublishProperties.None, bufferOf(ByteArray(100))) },
                {
                    OraclePublish.encodeInto(
                        it,
                        d,
                        Retain.NotRetained,
                        "a",
                        OraclePublishProperties.None.withUserProperties(UserProperties.of("n\u0000", "v")),
                        bufferOf(ByteArray(1)),
                    )
                },
                {
                    OraclePublish.encodeInto(
                        it,
                        d,
                        Retain.NotRetained,
                        "a",
                        OraclePublishProperties.None.withResponseTopic(TextProperty.Present("r/#")),
                        bufferOf(ByteArray(1)),
                    )
                },
                {
                    OracleAckKind.PubAck.encodeInto(
                        it,
                        PacketId.of(1),
                        ReasonCode.QuotaExceeded,
                        OracleAckProperties.None.withReasonString(TextProperty.Present("x".repeat(70_000))),
                    )
                },
            )
        val genCases =
            listOf<(com.ditchoom.buffer.PlatformBuffer) -> Unit>(
                { Mqtt5Publish.encodeInto(it, d, Retain.NotRetained, "a/+", GenPublishProperties.None, bufferOf(ByteArray(1))) },
                { Mqtt5Publish.encodeInto(it, d, Retain.NotRetained, "a\u0000", GenPublishProperties.None, bufferOf(ByteArray(1))) },
                { Mqtt5Publish.encodeInto(it, d, Retain.NotRetained, "", GenPublishProperties.None, bufferOf(ByteArray(1))) },
                { Mqtt5Publish.encodeInto(it, d, Retain.NotRetained, "a\uD800", GenPublishProperties.None, bufferOf(ByteArray(1))) },
                { Mqtt5Publish.encodeInto(it, d, Retain.NotRetained, "a/b", GenPublishProperties.None, bufferOf(ByteArray(100))) },
                {
                    Mqtt5Publish.encodeInto(
                        it,
                        d,
                        Retain.NotRetained,
                        "a",
                        GenPublishProperties.None.withUserProperties(UserProperties.of("n\u0000", "v")),
                        bufferOf(ByteArray(1)),
                    )
                },
                {
                    Mqtt5Publish.encodeInto(
                        it,
                        d,
                        Retain.NotRetained,
                        "a",
                        GenPublishProperties.None.withResponseTopic(TextProperty.Present("r/#")),
                        bufferOf(ByteArray(1)),
                    )
                },
                {
                    Mqtt5PubAckKind.PubAck.encodeInto(
                        it,
                        PacketId.of(1),
                        ReasonCode.QuotaExceeded,
                        GenAckProperties.None.withReasonString(TextProperty.Present("x".repeat(70_000))),
                    )
                },
            )
        for (k in oracleCases.indices) {
            assertEquals(refusal(oracleCases[k]), refusal(genCases[k]), "case $k")
        }
    }

    private fun refusal(encode: (com.ditchoom.buffer.PlatformBuffer) -> Unit): String {
        val out = BufferFactory.Default.allocate(64.bytes)
        return try {
            encode(out)
            "wrote ${out.position()}"
        } catch (e: MqttEncodeException) {
            "${e.refusal} wrote ${out.position()}"
        }
    }

    @Test
    fun headAccessorsMatchWithoutCopying() {
        val props =
            OraclePublishProperties.None
                .withTopicAlias(TopicAlias.of(9))
                .withCorrelationData(BinaryProperty.Present(bytesOf("cid")))
        val bytes =
            com.ditchoom.buffer.codec.test.lent.mqtt.publishBytes(
                Delivery.exactlyOnce(PacketId.of(77)).redelivered(),
                Retain.Retained,
                "s/x",
                props,
                "payload".encodeToByteArray(),
            )
        val input = bufferOf(bytes)
        val frame = Mqtt5Frames.peek(input, LIMIT).fold({ it }, { error("need $it") })
        val head = Mqtt5Publish.head(input, frame)
        assertEquals(Delivery.exactlyOnce(PacketId.of(77)).redelivered(), head.delivery)
        assertEquals(Retain.Retained, head.retain)
        assertEquals(3, head.topicLength)
        assertEquals("s/x", head.withTopic(input) { it.readString(it.remaining()) })
        assertEquals(TopicAlias.of(9), head.topicAlias(input))
        assertEquals(7, head.payloadLength(input))
        assertEquals(0, input.position())
    }
}
