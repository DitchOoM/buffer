package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.test.lent.gen.AckProperties
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Disconnect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PubAckKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Publish
import com.ditchoom.buffer.codec.test.lent.gen.PublishProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.ReasonCode
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.TopicAlias
import com.ditchoom.buffer.codec.test.lent.mqtt.bufferOf
import com.ditchoom.buffer.codec.test.lent.mqtt.hex
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import com.ditchoom.buffer.codec.test.lent.mqtt.PublishProperties as OraclePublishProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.publishBytes as oraclePublishBytes

/**
 * The generated common paths allocate nothing, as the hand-written ones do. Each gate is the least
 * of 8 rounds of 10,000 operations. Run under C2 by `jvmTest` and under C1 only with
 * `-PcodecTestJvmArgs=-XX:TieredStopAtLevel=1`, where escape analysis does not help.
 */
class LentAllocationGateTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private var sink = 0L

    private fun gate(
        name: String,
        op: () -> Unit,
    ) {
        repeat(20_000) { op() }
        var least = Long.MAX_VALUE
        repeat(8) {
            val before = threads.getCurrentThreadAllocatedBytes()
            for (i in 0 until 10_000) op()
            val after = threads.getCurrentThreadAllocatedBytes()
            least = minOf(least, after - before)
        }
        println("ALLOC generated $name: least of 8 x 10000 = $least B")
        assertEquals(0L, least, "$name allocated $least B per 10,000 ops")
    }

    @Test
    fun publishDecodeWithoutProperties() {
        val input =
            bufferOf(
                oraclePublishBytes(
                    Delivery.atLeastOnce(PacketId.of(5)),
                    Retain.NotRetained,
                    "sensors/a/b",
                    OraclePublishProperties.None,
                    ByteArray(64),
                ),
            )
        gate("PUBLISH QoS1 decode, no properties") {
            val frame = Mqtt5Frames.peek(input, 1 shl 20).fold({ it }, { fail() })
            val head = Mqtt5Publish.head(input, frame)
            val d = head.delivery
            sink += d.qos.ordinal + d.fold({ 0 }, { id, _ -> id.value }) + head.retain.ordinal
            sink += head.topicAlias(input).fold({ 0 }, { it })
            sink += head.withTopic(input) { it.remaining() }
            sink += head.payloadOffset(input) + head.payloadLength(input)
            if (head.properties(input) !== PublishProperties.None) fail()
        }
    }

    @Test
    fun publishDecodeWithTopicAliasOnly() {
        val input =
            bufferOf(
                oraclePublishBytes(
                    Delivery.AtMostOnce,
                    Retain.NotRetained,
                    "",
                    OraclePublishProperties.None.withTopicAlias(TopicAlias.of(4)),
                    ByteArray(64),
                ),
            )
        gate("PUBLISH decode, Topic Alias only") {
            val frame = Mqtt5Frames.peek(input, 1 shl 20).fold({ it }, { fail() })
            val head = Mqtt5Publish.head(input, frame)
            sink += head.topicAlias(input).fold({ 0 }, { it }) + head.payloadLength(input)
        }
    }

    @Test
    fun pubAckDecode() {
        val input = bufferOf(hex("40 02 00 01"))
        gate("PUBACK decode + properties") {
            val frame = Mqtt5Frames.peek(input, 1 shl 20).fold({ it }, { fail() })
            val ack = Mqtt5PubAckKind.PubAck.decode(input, frame)
            sink += ack.packetId.value + ack.reason.raw
            if (Mqtt5PubAckKind.PubAck.properties(input, frame) !== AckProperties.None) fail()
        }
    }

    @Test
    fun disconnectDecode() {
        val disconnect = bufferOf(hex("e0 00"))
        gate("DISCONNECT E0 00 decode") {
            val frame = Mqtt5Frames.peek(disconnect, 1 shl 20).fold({ it }, { fail() })
            if (Mqtt5Disconnect.decode(disconnect, frame) !== Mqtt5Disconnect.Normal) fail()
        }
    }

    @Test
    fun encodeIntoAReusedBuffer() {
        val out = BufferFactory.Default.allocate(1024.bytes)
        val payload = bufferOf(ByteArray(64))
        val delivery = Delivery.atLeastOnce(PacketId.of(5))
        gate("PUBLISH encode, PublishProperties.None") {
            out.position(0)
            Mqtt5Publish.encodeInto(out, delivery, Retain.NotRetained, "sensors/a/b", PublishProperties.None, payload)
        }
        val aliased = PublishProperties.None.withTopicAlias(TopicAlias.of(4))
        gate("PUBLISH encode, prebuilt Topic Alias properties") {
            out.position(0)
            Mqtt5Publish.encodeInto(out, delivery, Retain.NotRetained, "", aliased, payload)
        }
        val id = PacketId.of(5)
        gate("PUBACK encode, Success + None") {
            out.position(0)
            Mqtt5PubAckKind.PubAck.encodeInto(out, id, ReasonCode.Success, AckProperties.None)
        }
        gate("DISCONNECT Normal encode") {
            out.position(0)
            Mqtt5Disconnect.Normal.encodeInto(out)
        }
    }
}
