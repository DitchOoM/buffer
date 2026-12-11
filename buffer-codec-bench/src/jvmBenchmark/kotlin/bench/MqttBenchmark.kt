package bench

import bench.mqtt.DECODE_CTX
import bench.mqtt.GENERATED
import bench.mqtt.HandMqtt
import bench.mqtt.Kind
import bench.mqtt.KxConnect
import bench.mqtt.KxMqtt
import bench.mqtt.KxPubAck
import bench.mqtt.KxPublish
import bench.mqtt.MqttFixtures
import bench.mqtt.SlicePayload
import bench.mqtt.Text
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttPacket
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.createBufferPool
import org.openjdk.jmh.annotations.Benchmark
import org.openjdk.jmh.annotations.BenchmarkMode
import org.openjdk.jmh.annotations.Fork
import org.openjdk.jmh.annotations.Measurement
import org.openjdk.jmh.annotations.Mode
import org.openjdk.jmh.annotations.OperationsPerInvocation
import org.openjdk.jmh.annotations.OutputTimeUnit
import org.openjdk.jmh.annotations.Param
import org.openjdk.jmh.annotations.Scope
import org.openjdk.jmh.annotations.Setup
import org.openjdk.jmh.annotations.State
import org.openjdk.jmh.annotations.Warmup
import org.openjdk.jmh.infra.Blackhole
import java.util.concurrent.TimeUnit

const val N = 10_000

/**
 * Case 1: decode a pre-filled buffer of [N] concatenated MQTT 3.1.1 packets, and encode [N]
 * packets into one output buffer. Scores are per MESSAGE (OperationsPerInvocation = N).
 */
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class MqttBenchmark {
    @Param("PUBLISH_16", "PUBLISH_1K", "CONNECT", "PUBACK")
    var kind: String = ""

    @Param("ASCII", "CJK")
    var text: String = ""

    private lateinit var input: PlatformBuffer
    private lateinit var output: PlatformBuffer
    private lateinit var packets: Array<MqttPacket<SlicePayload>>
    private lateinit var kxValues: Array<Any>
    private lateinit var kxHeaders: IntArray
    private lateinit var pool: BufferPool
    private var len = 0

    @Setup
    fun setup() {
        val f = MqttFixtures(Kind.valueOf(kind), Text.valueOf(text))
        packets = Array(N) { f.packet(it) }
        val kx = Array(N) { f.kx(it) }
        kxValues = Array(N) { kx[it].second }
        kxHeaders = IntArray(N) { kx[it].first }
        output = BufferFactory.Default.allocate((N * 1200).bytes)
        for (p in packets) HandMqtt.encode(p, output)
        len = output.position()
        input = BufferFactory.Default.allocate(len.bytes)
        output.resetForRead()
        input.write(output)
        input.resetForRead()
        pool = createBufferPool(threadingMode = ThreadingMode.SingleThreaded)
        System.err.println("MqttBenchmark $kind/$text: ${len / N} B/msg, buffer=${input::class.simpleName}")
    }

    private fun rewind(): ReadBuffer = input.also { it.position(0); it.setLimit(len) }

    private fun clear(): PlatformBuffer = output.also { it.resetForWrite() }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeGenerated(bh: Blackhole) {
        val b = rewind()
        while (b.remaining() > 0) bh.consume(GENERATED.decode(b, DECODE_CTX))
    }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeHand(bh: Blackhole) {
        val b = rewind()
        while (b.remaining() > 0) bh.consume(HandMqtt.decode(b))
    }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeKotlinx(bh: Blackhole) {
        val b = rewind()
        while (b.remaining() > 0) bh.consume(KxMqtt.decode(b))
    }

    /** Generated encode: one framed ReadBuffer per message from BufferFactory.Default, copied out. */
    @Benchmark @OperationsPerInvocation(N)
    fun encodeGeneratedDefault(): Int {
        val out = clear()
        for (p in packets) {
            val r = GENERATED.encode(p, EncodeContext.Empty, BufferFactory.Default)
            out.write(r)
            (r as PlatformBuffer).freeNativeMemory()
        }
        return out.position()
    }

    /** Same, with the per-message buffer recycled through a single-threaded pool. */
    @Benchmark @OperationsPerInvocation(N)
    fun encodeGeneratedPooled(): Int {
        val out = clear()
        for (p in packets) {
            val r = GENERATED.encode(p, EncodeContext.Empty, pool)
            out.write(r)
            (r as PlatformBuffer).freeNativeMemory()
        }
        return out.position()
    }

    /** Generated size-first `encodeInto`, through the dispatcher, straight into the output buffer. */
    @Benchmark @OperationsPerInvocation(N)
    fun encodeGeneratedInto(): Int {
        val out = clear()
        for (p in packets) GENERATED.encodeInto(out, p, EncodeContext.Empty)
        return out.position()
    }

    @Benchmark @OperationsPerInvocation(N)
    fun encodeHand(): Int {
        val out = clear()
        for (p in packets) HandMqtt.encode(p, out)
        return out.position()
    }

    @Benchmark @OperationsPerInvocation(N)
    fun encodeKotlinx(): Int {
        val out = clear()
        for (i in 0 until N) {
            when (val v = kxValues[i]) {
                is KxPublish -> KxMqtt.encode(kxHeaders[i], KxPublish.serializer(), v, out)
                is KxPubAck -> KxMqtt.encode(kxHeaders[i], KxPubAck.serializer(), v, out)
                is KxConnect -> KxMqtt.encode(kxHeaders[i], KxConnect.serializer(), v, out)
            }
        }
        return out.position()
    }
}
