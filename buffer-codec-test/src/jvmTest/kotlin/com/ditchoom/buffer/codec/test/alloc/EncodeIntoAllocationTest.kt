package com.ditchoom.buffer.codec.test.alloc

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.protocols.encodeinto.Blob
import com.ditchoom.buffer.codec.test.protocols.encodeinto.ExactBlobCodec
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttConnectFlags
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacket
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacketCodec
import com.ditchoom.buffer.codec.test.protocols.payload.BinaryData
import com.ditchoom.buffer.codec.test.protocols.payload.PacketId
import com.ditchoom.buffer.managed
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A codec whose every part reports an exact size encodes in place with no allocation: no scratch
 * buffer, no slice, no boxed WireSize, no staged chain. Measured per thread with
 * `getThreadAllocatedBytes`; the gate is the smallest of [ROUNDS] rounds, because a JIT compile
 * request can charge a one-off allocation to the thread that triggers it.
 */
class EncodeIntoAllocationTest {
    private val heap = BufferFactory.managed()
    private val codec = MqttPacketCodec(ExactBlobCodec)
    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun blob(size: Int): Blob {
        val b = heap.allocate(size.bytes)
        repeat(size) { b.writeByte(it.toByte()) }
        b.resetForRead()
        return Blob(b)
    }

    private val packets: Map<String, MqttPacket<Blob>> =
        mapOf(
            "publish 16 B ascii" to MqttPacket.Publish(topic = "sensors/temp/1", payload = blob(16)),
            "publish 1 KiB cjk qos1" to MqttPacket.Publish(MqttFixedHeader(0x32u), "センサー/温度", PacketId(9u), blob(1024)),
            "puback" to MqttPacket.PubAck(packetIdentifier = 42u),
            "connect" to
                MqttPacket.Connect(
                    protocolName = "MQTT",
                    protocolLevel = 4u,
                    connectFlags = MqttConnectFlags(0xC6u),
                    keepAliveSeconds = 60u,
                    clientId = "client-0001",
                    willTopic = "will/topic",
                    willPayload = BinaryData(byteArrayOf(1, 2, 3, 4)),
                    username = "user",
                    password = BinaryData(byteArrayOf(5, 6, 7, 8)),
                ),
        )

    // Bytes allocated by MESSAGES encodes in the quietest round.
    private fun bytesPerRound(
        destination: PlatformBuffer,
        packet: MqttPacket<Blob>,
    ): Long {
        val thread = Thread.currentThread().id
        var smallest = Long.MAX_VALUE
        repeat(ROUNDS) {
            val before = threads.getThreadAllocatedBytes(thread)
            repeat(MESSAGES) {
                destination.position(0)
                codec.encodeInto(destination, packet, EncodeContext.Empty)
            }
            smallest = minOf(smallest, threads.getThreadAllocatedBytes(thread) - before)
        }
        return smallest
    }

    @Test
    fun allExactCodecsEncodeIntoWithoutAllocating() {
        for (destination in listOf(heap.allocate(4096.bytes), BufferFactory.Default.allocate(4096.bytes))) {
            for ((label, packet) in packets) {
                repeat(WARMUP) {
                    destination.position(0)
                    codec.encodeInto(destination, packet, EncodeContext.Empty)
                }
                assertEquals(0L, bytesPerRound(destination, packet), "$label into ${destination::class.simpleName}, bytes per $MESSAGES")
            }
        }
    }

    private companion object {
        const val ROUNDS = 8
        const val MESSAGES = 20_000
        const val WARMUP = 50_000
    }
}
