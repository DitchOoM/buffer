package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.test.lent.gen.AckProperties
import com.ditchoom.buffer.codec.test.lent.gen.ConnectFlags
import com.ditchoom.buffer.codec.test.lent.gen.ConnectProperties
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311AckKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Connect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Publish
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt311Subscribe
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Connect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PubRelKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Subscribe
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Subscription
import com.ditchoom.buffer.codec.test.lent.gen.ProtocolLevel
import com.ditchoom.buffer.codec.test.lent.gen.ProtocolName
import com.ditchoom.buffer.codec.test.lent.gen.ProtocolNameLength
import com.ditchoom.buffer.codec.test.lent.gen.SubscribeProperties
import com.ditchoom.buffer.codec.test.lent.gen.WillProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.KeepAlive
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.QoS
import com.ditchoom.buffer.codec.test.lent.mqtt.ReasonCode
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionStart
import com.ditchoom.buffer.codec.test.lent.mqtt.SubscriptionOptions
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.bufferOf
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Connect as Oracle311Connect
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Credentials as Oracle311Credentials
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Subscribe as Oracle311Subscribe
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt311Subscription as Oracle311Subscription
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Connect as OracleConnect
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Credentials as OracleCredentials
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Subscribe as OracleSubscribe
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Subscription as OracleSubscription

/**
 * CONNECT, SUBSCRIBE, the QoS 2 acks and 3.1.1's PUBLISH and acks, decoded through their heads and
 * encoded from prebuilt values, allocate nothing. As [LentAllocationGateTest]: the least of 8
 * rounds of 10,000, under C2, and under C1 with `-PcodecTestJvmArgs=-XX:TieredStopAtLevel=1`.
 */
class LentControlAllocationGateTest {
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private var sink = 0L
    private val out = BufferFactory.Default.allocate(1024.bytes)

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

    private fun bytes(
        size: Int,
        write: (com.ditchoom.buffer.WriteBuffer) -> Unit,
    ) = bufferOf(
        com.ditchoom.buffer.codec.test.lent.mqtt
            .encoded(size, write),
    )

    @Test
    fun connect5() {
        val c = OracleConnect("client-1").withCredentials(OracleCredentials.UsernameAndPassword("user", bufferOf(ByteArray(8))))
        val input = bytes(c.wireSize()) { c.encodeInto(it) }
        gate("CONNECT 5.0 decode, credentials") {
            val frame = Mqtt5Frames.peek(input, 1 shl 20).fold({ it }, { fail() })
            val h = Mqtt5Connect.head(input, frame)
            sink += h.flags.raw + h.keepAlive(input).seconds + h.withClientId(input) { it.remaining() }
            sink += h.withUsername(input, { 0 }, { it.remaining() }) + h.withPassword(input, { 0 }, { it.remaining() })
            if (h.properties(input) !== ConnectProperties.None || h.willProperties(input) !== WillProperties.None) fail()
        }
        val flags = ConnectFlags.of(SessionStart.Clean, null, username = true, password = true)
        val username = TextProperty.Present("user")
        val password = BinaryProperty.Present(bufferOf(ByteArray(8)))
        gate("CONNECT 5.0 encode, credentials") {
            out.position(0)
            Mqtt5Connect.encodeInto(
                out,
                ProtocolNameLength.Four,
                ProtocolName.Mqtt,
                ProtocolLevel.V5,
                flags,
                KeepAlive.seconds(60),
                ConnectProperties.None,
                "client-1",
                WillProperties.None,
                TextProperty.Absent,
                BinaryProperty.Absent,
                username,
                password,
            )
        }
    }

    @Test
    fun subscribe5() {
        val s =
            OracleSubscribe(
                PacketId.of(3),
                listOf(
                    OracleSubscription("a/+/c", SubscriptionOptions.of(QoS.AtLeastOnce)),
                    OracleSubscription("b/#", SubscriptionOptions.of(QoS.AtMostOnce)),
                ),
            )
        val input = bytes(s.wireSize()) { s.encodeInto(it) }
        gate("SUBSCRIBE 5.0 decode, forEach") {
            val frame = Mqtt5Frames.peek(input, 1 shl 20).fold({ it }, { fail() })
            val h = Mqtt5Subscribe.head(input, frame)
            sink += h.packetId.value
            h.forEachMqtt5Subscription(input) { e -> sink += e.options(input).raw + e.withFilter(input) { it.remaining() } }
            if (h.properties(input) !== SubscribeProperties.None) fail()
        }
        val list =
            listOf(
                Mqtt5Subscription("a/+/c", SubscriptionOptions.of(QoS.AtLeastOnce)),
                Mqtt5Subscription("b/#", SubscriptionOptions.of(QoS.AtMostOnce)),
            )
        val id = PacketId.of(3)
        gate("SUBSCRIBE 5.0 encode, prebuilt list") {
            out.position(0)
            Mqtt5Subscribe.encodeInto(out, id, SubscribeProperties.None, list)
        }
    }

    @Test
    fun pubRel5() {
        val input = bufferOf(byteArrayOf(0x62, 2, 0, 9))
        val id = PacketId.of(9)
        gate("PUBREL 5.0 decode + properties") {
            val frame = Mqtt5Frames.peek(input, 1 shl 20).fold({ it }, { fail() })
            val ack = Mqtt5PubRelKind.PubRel.decode(input, frame)
            sink += ack.packetId.value + ack.reason.raw
            if (Mqtt5PubRelKind.PubRel.properties(input, frame) !== AckProperties.None) fail()
        }
        gate("PUBCOMP 5.0 encode") {
            out.position(0)
            Mqtt5PubRelKind.PubComp.encodeInto(out, id, ReasonCode.Success, AckProperties.None)
        }
    }

    @Test
    fun mqtt311() {
        val c = Oracle311Connect("client-1").withCredentials(Oracle311Credentials.UsernameAndPassword("user", bufferOf(ByteArray(8))))
        val connect = bytes(c.wireSize()) { c.encodeInto(it) }
        gate("CONNECT 3.1.1 decode, credentials") {
            val frame = Mqtt311Frames.peek(connect, 1 shl 20).fold({ it }, { fail() })
            val h = Mqtt311Connect.head(connect, frame)
            sink += h.flags.raw + h.withClientId(connect) { it.remaining() } + h.withPassword(connect, { 0 }, { it.remaining() })
        }
        val s = Oracle311Subscribe(PacketId.of(3), listOf(Oracle311Subscription("a/+/c", QoS.AtLeastOnce)))
        val subscribe = bytes(s.wireSize()) { s.encodeInto(it) }
        gate("SUBSCRIBE 3.1.1 decode, forEach") {
            val frame = Mqtt311Frames.peek(subscribe, 1 shl 20).fold({ it }, { fail() })
            val h = Mqtt311Subscribe.head(subscribe, frame)
            h.forEachMqtt311Subscription(subscribe) { e -> sink += e.qos(subscribe).qos.level }
        }
        val payload = bufferOf(ByteArray(64))
        val delivery = Delivery.atLeastOnce(PacketId.of(5))
        gate("PUBLISH 3.1.1 encode") {
            out.position(0)
            Mqtt311Publish.encodeInto(out, delivery, Retain.NotRetained, "sensors/a", payload)
        }
        out.position(0)
        Mqtt311Publish.encodeInto(out, delivery, Retain.NotRetained, "sensors/a", payload)
        val publish = bufferOf(ByteArray(out.position()) { out[it] })
        gate("PUBLISH 3.1.1 decode") {
            val frame = Mqtt311Frames.peek(publish, 1 shl 20).fold({ it }, { fail() })
            val h = Mqtt311Publish.head(publish, frame)
            sink += h.delivery.qos.ordinal + h.withTopic(publish) { it.remaining() } + h.withPayload(publish) { it.remaining() }
        }
        val ack = bufferOf(byteArrayOf(0x62, 2, 0, 9))
        val id = PacketId.of(9)
        gate("PUBREL 3.1.1 decode and encode") {
            val frame = Mqtt311Frames.peek(ack, 1 shl 20).fold({ it }, { fail() })
            sink +=
                Mqtt311AckKind.PubRel
                    .decode(ack, frame)
                    .packetId.value
            out.position(0)
            Mqtt311AckKind.PubRel.encodeInto(out, id)
        }
    }
}
