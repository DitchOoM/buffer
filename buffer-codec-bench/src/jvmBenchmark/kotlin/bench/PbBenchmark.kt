package bench

import bench.mqtt.Text
import bench.pb.BcOrder
import bench.pb.BcOrderCodec
import bench.pb.HandPb
import bench.pb.KpOrder
import bench.pb.bcOrder
import bench.pb.toFull
import bench.pb.toKx
import bench.pb.toLite
import bench.pb.toWire
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.toMutableNativeData
import com.ditchoom.buffer.toNativeData
import com.ditchoom.buffer.writeBytes
import com.google.protobuf.CodedInputStream
import com.google.protobuf.CodedOutputStream
import com.google.protobuf.ExtensionRegistryLite
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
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
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/**
 * Case 2: a protobuf-shaped Order (varints, fixed32, sint64, nested message, repeated message,
 * packed repeated varint, strings). Protobuf decoders read N length-delimited Orders written by
 * protobuf-java; buffer-codec reads its own fixed-order equivalent (NOT protobuf wire format).
 */
@OptIn(ExperimentalSerializationApi::class)
@State(Scope.Thread)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 4, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
open class PbBenchmark {
    @Param("ASCII", "CJK")
    var text: String = ""

    private lateinit var pbIn: PlatformBuffer
    private lateinit var bcIn: PlatformBuffer
    private lateinit var output: PlatformBuffer
    private lateinit var bc: Array<BcOrder>
    private lateinit var full: Array<bench.pb.full.Order>
    private lateinit var lite: Array<bench.pb.lite.Order>
    private lateinit var wire: Array<bench.pb.wire.Order>
    private lateinit var kx: Array<KpOrder>
    private var pbLen = 0
    private var bcLen = 0

    @Setup
    fun setup() {
        val t = Text.valueOf(text)
        bc = Array(N) { bcOrder(it, t) }
        full = Array(N) { bc[it].toFull() }
        lite = Array(N) { bc[it].toLite() }
        wire = Array(N) { bc[it].toWire() }
        kx = Array(N) { bc[it].toKx() }
        val bos = ByteArrayOutputStream()
        for (m in full) m.writeDelimitedTo(bos)
        val pb = bos.toByteArray()
        pbLen = pb.size
        pbIn = BufferFactory.Default.allocate(pbLen.bytes).apply { writeBytes(pb); resetForRead() }
        output = BufferFactory.Default.allocate((N * 400).bytes)
        for (m in bc) BcOrderCodec.encode(output, m, EncodeContext.Empty)
        bcLen = output.position()
        output.resetForRead()
        bcIn = BufferFactory.Default.allocate(bcLen.bytes).apply { write(output); resetForRead() }
        System.err.println("PbBenchmark $text: protobuf ${pbLen / N} B/msg, buffer-codec ${bcLen / N} B/msg")
    }

    private fun pb(): ReadBuffer = pbIn.also { it.position(0); it.setLimit(pbLen) }

    private fun bcb(): ReadBuffer = bcIn.also { it.position(0); it.setLimit(bcLen) }

    private fun clear(): PlatformBuffer = output.also { it.resetForWrite() }

    private fun varint32(b: ReadBuffer): Int {
        var r = 0
        var s = 0
        while (true) {
            val x = b.readByte().toInt()
            r = r or ((x and 0x7F) shl s)
            if (x and 0x80 == 0) return r
            s += 7
        }
    }

    private fun putVarint(
        b: PlatformBuffer,
        value: Int,
    ) {
        var v = value
        while (v and 0x7F.inv() != 0) {
            b.writeByte(((v and 0x7F) or 0x80).toByte())
            v = v ushr 7
        }
        b.writeByte(v.toByte())
    }

    // ---- decode ----

    @Benchmark @OperationsPerInvocation(N)
    fun decodeGeneratedFixedOrder(bh: Blackhole) {
        val b = bcb()
        while (b.remaining() > 0) bh.consume(BcOrderCodec.decode(b, DecodeContext.Empty))
    }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeHandProtobufOnBuffer(bh: Blackhole) {
        val b = pb()
        while (b.remaining() > 0) bh.consume(HandPb.decodeDelimited(b))
    }

    /** protobuf-java straight off the direct ByteBuffer (UnsafeDirectNioDecoder): no copy. */
    @Benchmark @OperationsPerInvocation(N)
    fun decodeProtobufJava(bh: Blackhole) {
        val cis = CodedInputStream.newInstance(pb().toNativeData().byteBuffer)
        val reg = ExtensionRegistryLite.getEmptyRegistry()
        val parser = bench.pb.full.Order.parser()
        while (!cis.isAtEnd) {
            val lim = cis.pushLimit(cis.readRawVarint32())
            bh.consume(parser.parsePartialFrom(cis, reg))
            cis.popLimit(lim)
        }
    }

    @Benchmark @OperationsPerInvocation(N)
    fun decodeProtobufLite(bh: Blackhole) {
        val cis = CodedInputStream.newInstance(pb().toNativeData().byteBuffer)
        val reg = ExtensionRegistryLite.getEmptyRegistry()
        val parser = bench.pb.lite.Order.parser()
        while (!cis.isAtEnd) {
            val lim = cis.pushLimit(cis.readRawVarint32())
            bh.consume(parser.parsePartialFrom(cis, reg))
            cis.popLimit(lim)
        }
    }

    /** Wire decodes from a ByteArray (its fastest path), so the copy out of the buffer is included. */
    @Benchmark @OperationsPerInvocation(N)
    fun decodeWire(bh: Blackhole) {
        val b = pb()
        while (b.remaining() > 0) bh.consume(bench.pb.wire.Order.ADAPTER.decode(b.readByteArray(varint32(b))))
    }

    /** kotlinx ProtoBuf is ByteArray-only: the copy out of the buffer is included. */
    @Benchmark @OperationsPerInvocation(N)
    fun decodeKotlinxProtoBuf(bh: Blackhole) {
        val b = pb()
        while (b.remaining() > 0) bh.consume(ProtoBuf.decodeFromByteArray(KpOrder.serializer(), b.readByteArray(varint32(b))))
    }

    // ---- encode ----

    @Benchmark @OperationsPerInvocation(N)
    fun encodeGeneratedFixedOrder(): Int {
        val out = clear()
        for (m in bc) BcOrderCodec.encode(out, m, EncodeContext.Empty)
        return out.position()
    }

    @Benchmark @OperationsPerInvocation(N)
    fun encodeHandProtobufOnBuffer(): Int {
        val out = clear()
        for (m in bc) HandPb.encodeDelimited(m, out)
        return out.position()
    }

    /** protobuf-java straight into the direct ByteBuffer (UnsafeDirectNioEncoder): no copy. */
    @Benchmark @OperationsPerInvocation(N)
    fun encodeProtobufJava(): Int {
        val out = clear()
        val bb: ByteBuffer = out.toMutableNativeData().byteBuffer
        val cos = CodedOutputStream.newInstance(bb)
        for (m in full) {
            cos.writeUInt32NoTag(m.serializedSize)
            m.writeTo(cos)
        }
        cos.flush()
        return cos.totalBytesWritten
    }

    @Benchmark @OperationsPerInvocation(N)
    fun encodeProtobufLite(): Int {
        val out = clear()
        val bb: ByteBuffer = out.toMutableNativeData().byteBuffer
        val cos = CodedOutputStream.newInstance(bb)
        for (m in lite) {
            cos.writeUInt32NoTag(m.serializedSize)
            m.writeTo(cos)
        }
        cos.flush()
        return cos.totalBytesWritten
    }

    @Benchmark @OperationsPerInvocation(N)
    fun encodeWire(): Int {
        val out = clear()
        for (m in wire) {
            val bytes = bench.pb.wire.Order.ADAPTER.encode(m)
            putVarint(out, bytes.size)
            out.writeBytes(bytes)
        }
        return out.position()
    }

    @Benchmark @OperationsPerInvocation(N)
    fun encodeKotlinxProtoBuf(): Int {
        val out = clear()
        for (m in kx) {
            val bytes = ProtoBuf.encodeToByteArray(KpOrder.serializer(), m)
            putVarint(out, bytes.size)
            out.writeBytes(bytes)
        }
        return out.position()
    }
}
