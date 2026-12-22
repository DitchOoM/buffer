package com.ditchoom.buffer.codec.test.protocols.packed

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The wire bytes of a `@Packed` value class equal those of a `data class` with the same fields in the
 * same order, in both directions, for random values (seeded, so a failure reproduces).
 */
class PackedWireParityTest {
    private val iterations = 2_000

    private fun <T> bytesOf(
        codec: Codec<T>,
        value: T,
        order: ByteOrder,
    ): ByteArray {
        val buf = BufferFactory.Default.allocate(32.bytes, order)
        codec.encode(buf, value, EncodeContext.Empty)
        buf.resetForRead()
        return ByteArray(buf.remaining()) { buf.readByte() }
    }

    private fun <T> decode(
        codec: Codec<T>,
        wire: ByteArray,
        order: ByteOrder,
    ): T {
        val buf = BufferFactory.Default.allocate(32.bytes, order)
        wire.forEach { buf.writeByte(it) }
        buf.resetForRead()
        return codec.decode(buf, DecodeContext.Empty).also { assertEquals(0, buf.remaining(), "all bytes read") }
    }

    /** Packed and twin agree on bytes, and each decodes the other's bytes to equal field values. */
    private fun <P, D> parity(
        name: String,
        packed: Codec<P>,
        twin: Codec<D>,
        make: (Random) -> Pair<P, D>,
        wireBytes: Int,
    ) {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val random = Random(0x5EED)
            repeat(iterations) { i ->
                val (p, d) = make(random)
                val packedWire = bytesOf(packed, p, order)
                val twinWire = bytesOf(twin, d, order)
                assertContentEquals(twinWire, packedWire, "$name encode #$i ($order)")
                assertEquals(wireBytes, packedWire.size, "$name width")
                assertEquals(d, decode(twin, packedWire, order), "$name twin decodes packed bytes #$i")
                assertEquals(p, decode(packed, twinWire, order), "$name packed decodes twin bytes #$i")
            }
        }
        assertEquals(WireSize.exact(wireBytes.bytes), packed.wireSize, "$name wireSize")
    }

    // NaN payloads are kept bit for bit; compare through raw bits via the twin's equals.
    private fun Random.finiteFloat(): Float = nextInt(-1_000_000, 1_000_000) / 16f

    @Test
    fun reading() =
        parity("Reading", ReadingCodec, ReadingTwinCodec, {
            val c = it.finiteFloat()
            val s = it.nextInt().toShort()
            val k = it.nextInt().toShort()
            Reading(c, s, k) to ReadingTwin(c, s, k)
        }, 8)

    @Test
    fun mixed() =
        parity("Mixed", MixedCodec, MixedTwinCodec, {
            val on = it.nextBoolean()
            val small = it.nextInt().toByte()
            val us = it.nextInt().toUShort()
            val count = it.nextInt().toUInt()
            Mixed(on, small, us, count) to MixedTwin(on, small, us, count)
        }, 8)

    @Test
    fun rgbKeepsTheSpareByteZero() {
        parity("Rgb", RgbCodec, RgbTwinCodec, {
            val r = it.nextInt().toUByte()
            val g = it.nextInt().toUByte()
            val b = it.nextInt().toUByte()
            Rgb(r, g, b) to RgbTwin(r, g, b)
        }, 3)
        assertEquals(0x0A0B0C, Rgb(0x0Au, 0x0Bu, 0x0Cu).bits)
        assertEquals(0x0Bu.toUByte(), Rgb(0x0Au, 0x0Bu, 0x0Cu).g)
    }

    @Test
    fun unsignedStorage() {
        parity("Tag", TagCodec, TagTwinCodec, {
            val k = it.nextInt().toUByte()
            val id = it.nextInt().toUShort()
            Tag(k, id) to TagTwin(k, id)
        }, 3)
        parity("Wide", WideCodec, WideTwinCodec, {
            val a = it.nextInt()
            val b = it.nextInt().toShort()
            val c = it.nextInt().toByte()
            Wide(a, b, c) to WideTwin(a, b, c)
        }, 7)
    }

    @Test
    fun byteOrderAnnotations() {
        parity("LittleReading", LittleReadingCodec, LittleReadingTwinCodec, {
            val c = it.finiteFloat()
            val s = it.nextInt().toShort()
            val k = it.nextInt().toShort()
            LittleReading(c, s, k) to LittleReadingTwin(c, s, k)
        }, 8)
        parity("MixedOrder", MixedOrderCodec, MixedOrderTwinCodec, {
            val id = it.nextInt()
            val s = it.nextInt().toShort()
            val f = it.nextBoolean()
            MixedOrder(id, s, f) to MixedOrderTwin(id, s, f)
        }, 7)
    }

    @Test
    fun aPartThatIsAValueClass() =
        parity("Wrapped", WrappedCodec, WrappedTwinCodec, {
            val t = Celsius(it.finiteFloat())
            val s = it.nextInt().toShort()
            Wrapped(t, s) to WrappedTwin(t, s)
        }, 6)

    @Test
    fun aPackedFieldInsideAMessage() {
        val random = Random(7)
        repeat(500) {
            val id = random.nextInt().toUShort()
            val c = random.finiteFloat()
            val s = random.nextInt().toShort()
            val k = random.nextInt().toShort()
            val tail = random.nextInt().toUByte()
            val a = Envelope(id, Reading(c, s, k), tail)
            val b = EnvelopeTwin(id, ReadingTwin(c, s, k), tail)
            val wire = bytesOf(EnvelopeCodec, a, ByteOrder.BIG_ENDIAN)
            assertContentEquals(bytesOf(EnvelopeTwinCodec, b, ByteOrder.BIG_ENDIAN), wire)
            assertEquals(a, decode(EnvelopeCodec, wire, ByteOrder.BIG_ENDIAN))
        }
    }

    @Test
    fun partsReadBackAsBuilt() {
        val r = Reading(celsius = 21.5f, seconds = -90, sensor = 3)
        assertEquals(21.5f, r.celsius)
        assertEquals((-90).toShort(), r.seconds)
        assertEquals(3.toShort(), r.sensor)
        assertTrue(Float.NaN.toRawBits() == Reading(Float.NaN, 0, 0).celsius.toRawBits(), "NaN bits survive")
        val boundary = Mixed(true, Byte.MIN_VALUE, UShort.MAX_VALUE, UInt.MAX_VALUE)
        assertEquals(Byte.MIN_VALUE, boundary.small)
        assertEquals(UInt.MAX_VALUE, boundary.count)
    }
}
