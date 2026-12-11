package bench

import bench.json.Customer
import bench.json.customer
import bench.json.decodeIo
import bench.json.decodeMoshi
import bench.json.decodeString
import bench.json.encodeIo
import bench.json.encodeMoshi
import bench.json.encodeString
import bench.mqtt.DECODE_CTX
import bench.mqtt.GENERATED
import bench.mqtt.HandMqtt
import bench.mqtt.Kind
import bench.mqtt.KxMqtt
import bench.mqtt.MqttFixtures
import bench.mqtt.SlicePayload
import bench.mqtt.Text
import bench.pb.BcOrderCodec
import bench.pb.HandPb
import bench.pb.KpOrder
import bench.pb.bcOrder
import bench.pb.toFull
import bench.pb.toKx
import bench.pb.toWire
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacket
import com.ditchoom.buffer.writeBytes
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.io.ByteArrayOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/** Every approach in a case must agree on bytes and values before its timing means anything. */
@OptIn(ExperimentalSerializationApi::class)
class AgreementTest {
    private fun bytes(write: (WriteBuffer) -> Unit): ByteArray {
        val b = BufferFactory.Default.allocate((1 shl 22).bytes)
        write(b)
        b.resetForRead()
        return b.readByteArray(b.remaining())
    }

    private fun buf(a: ByteArray): PlatformBuffer = BufferFactory.Default.allocate(a.size.bytes).apply { writeBytes(a); resetForRead() }

    private fun MqttPacket<SlicePayload>.normalized(): String =
        when (this) {
            is MqttPacket.Publish -> "P(${header.raw},$topic,$packetId," + payload.bytes.let { it.slice().readByteArray(it.remaining()).toList() } + ")"
            else -> toString()
        }

    @Test
    fun mqttApproachesAgree() {
        for (kind in Kind.entries) for (text in Text.entries) {
            val f = MqttFixtures(kind, text)
            val packets = List(50) { f.packet(it) }
            val hand = bytes { out -> packets.forEach { HandMqtt.encode(it, out) } }
            val gen =
                bytes { out ->
                    packets.forEach {
                        val r = GENERATED.encode(it, EncodeContext.Empty, BufferFactory.Default)
                        out.write(r)
                    }
                }
            assertContentEquals(hand, gen, "generated encode $kind $text")
            val inPlace = bytes { out -> packets.forEach { GENERATED.encodeInto(out, it, EncodeContext.Empty) } }
            assertContentEquals(hand, inPlace, "generated in-place encode $kind $text")
            val kx =
                bytes { out ->
                    repeat(50) {
                        val (h, v) = f.kx(it)
                        when (v) {
                            is bench.mqtt.KxPublish -> KxMqtt.encode(h, bench.mqtt.KxPublish.serializer(), v, out)
                            is bench.mqtt.KxPubAck -> KxMqtt.encode(h, bench.mqtt.KxPubAck.serializer(), v, out)
                            is bench.mqtt.KxConnect -> KxMqtt.encode(h, bench.mqtt.KxConnect.serializer(), v, out)
                        }
                    }
                }
            assertContentEquals(hand, kx, "kotlinx encode $kind $text")
            val a = buf(hand)
            val b = buf(hand)
            val c = buf(hand)
            for (p in packets) {
                val g = GENERATED.decode(a, DECODE_CTX)
                assertEquals(p.normalized(), g.normalized(), "generated decode $kind $text")
                assertEquals(p.normalized(), HandMqtt.decode(b).normalized(), "hand decode $kind $text")
                KxMqtt.decode(c)
            }
            assertEquals(0, a.remaining())
            assertEquals(0, c.remaining())
        }
    }

    @Test
    fun protobufApproachesAgree() {
        for (text in Text.entries) {
            val orders = List(50) { bcOrder(it, text) }
            val bos = ByteArrayOutputStream()
            orders.forEach { it.toFull().writeDelimitedTo(bos) }
            val pj = bos.toByteArray()
            assertContentEquals(pj, bytes { out -> orders.forEach { HandPb.encodeDelimited(it, out) } }, "hand pb encode $text")
            val wire = orders.map { bench.pb.wire.Order.ADAPTER.encode(it.toWire()) }
            val kx = orders.map { ProtoBuf.encodeToByteArray(KpOrder.serializer(), it.toKx()) }
            val single = orders.map { it.toFull().toByteArray() }
            for (i in orders.indices) {
                assertContentEquals(single[i], wire[i], "wire encode $text")
                assertContentEquals(single[i], kx[i], "kotlinx encode $text")
            }
            val hb = buf(pj)
            for (o in orders) assertEquals(o, HandPb.decodeDelimited(hb))
            for (i in orders.indices) {
                assertEquals(orders[i].toWire(), bench.pb.wire.Order.ADAPTER.decode(single[i]))
                assertEquals(orders[i].toKx(), ProtoBuf.decodeFromByteArray(KpOrder.serializer(), single[i]))
            }
            val bc = bytes { out -> orders.forEach { BcOrderCodec.encode(out, it, EncodeContext.Empty) } }
            val bb = buf(bc)
            for (o in orders) assertEquals(o, BcOrderCodec.decode(bb, DecodeContext.Empty))
        }
    }

    @Test
    fun jsonApproachesAgree() {
        for (text in Text.entries) {
            val values = Array(50) { customer(it, text) }
            val s = bytes { encodeString(values, it) }
            assertContentEquals(s, bytes { encodeIo(values, it) }, "json-io encode $text")
            val m = bytes { encodeMoshi(values, it) }
            for (dec in listOf(::decodeIo, ::decodeString, ::decodeMoshi)) {
                for (input in listOf(s, m)) {
                    val got = ArrayList<Customer>()
                    dec(buf(input)) { got += it }
                    assertEquals(values.toList(), got, "decode $text")
                }
            }
        }
    }
}
