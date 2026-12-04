package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainStateException
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [ChainedWriteBuffer]: every hand-out is compared byte-for-byte with the same operations
 * written into one contiguous buffer. Chunks are 16 bytes so every boundary is crossed.
 */
class ChainedWriteBufferTests {
    private fun smallPool(maxPoolSize: Int = 4096) = BufferPool(maxPoolSize = maxPoolSize, defaultBufferSize = 16)

    private fun contiguous(
        byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
        block: (WriteBuffer) -> Unit,
    ): ByteArray {
        val buffer = BufferFactory.managed().allocate(1 shl 20, byteOrder)
        block(buffer)
        buffer.resetForRead()
        return buffer.readByteArray(buffer.remaining())
    }

    private fun ChainedWriteBuffer.handOutBytes(): ByteArray {
        val out = BufferFactory.managed().allocate(position())
        forEachSegment { segment -> out.write(segment) }
        out.resetForRead()
        return out.readByteArray(out.remaining())
    }

    private fun primitives(
        buffer: WriteBuffer,
        lead: Int,
    ) {
        repeat(lead) { buffer.writeByte(it.toByte()) }
        buffer.writeShort(0x0102)
        buffer.writeInt(0x03040506)
        buffer.writeLong(0x0708090A0B0C0D0EL)
        buffer.writeFloat(1.5f)
        buffer.writeDouble(-2.25)
        buffer.writeUShort(0xFEDCu)
        buffer.writeByte(0x7F)
    }

    @Test
    fun primitivesStraddlingEveryChunkBoundaryMatchContiguous() {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            for (lead in 0..17) {
                val chain = ChainedWriteBuffer(smallPool(), order)
                primitives(chain, lead)
                assertContentEquals(contiguous(order) { primitives(it, lead) }, chain.handOutBytes(), "$order lead=$lead")
                chain.release()
            }
        }
    }

    @Test
    fun utf8CodePointsStraddlingEveryChunkBoundaryMatchContiguous() {
        val text = "aé€😀b€😀é" // 1, 2, 3, 4-byte sequences
        for (lead in 0..17) {
            val chain = ChainedWriteBuffer(smallPool())
            repeat(lead) { chain.writeByte(1) }
            chain.writeText(text)
            val expected =
                contiguous {
                    repeat(lead) { _ -> it.writeByte(1) }
                    it.writeText(text)
                }
            assertContentEquals(expected, chain.handOutBytes(), "lead=$lead")
            assertEquals(lead + text.utf8Size(), chain.position())
            chain.release()
        }
    }

    @Test
    fun longMixedTextAcrossManyChunksMatchesContiguous() {
        val text = buildString { repeat(400) { append("ascii-").append("ü€😀") } }
        val chain = ChainedWriteBuffer(smallPool())
        chain.writeText(text, Utf8.Strict)
        assertContentEquals(contiguous { it.writeText(text, Utf8.Strict) }, chain.handOutBytes())
        chain.release()
    }

    @Test
    fun lenientSubstitutionOfUnpairedSurrogatesAtEveryOffsetMatchesContiguous() {
        for (lead in 0..20) {
            val text = "x".repeat(lead) + "\uD800" + "y" + "\uDC00" + "z".repeat(lead) + "\uD83D"
            val chain = ChainedWriteBuffer(smallPool())
            chain.writeText(text, Utf8.Lenient)
            assertContentEquals(contiguous { it.writeText(text, Utf8.Lenient) }, chain.handOutBytes(), "lead=$lead")
            chain.release()
        }
    }

    @Test
    fun strictRejectionWritesNothing() {
        val chain = ChainedWriteBuffer(smallPool())
        chain.writeText("prefix that spans chunks")
        val before = chain.position()
        val failure =
            assertFailsWith<MalformedTextException.UnpairedSurrogate> {
                chain.writeText("ok ok ok ok ok ok ok \uD800 tail", Utf8.Strict)
            }
        assertEquals(21, failure.charIndex)
        assertEquals(before, chain.position())
        assertContentEquals(contiguous { it.writeText("prefix that spans chunks") }, chain.handOutBytes())
        chain.release()
    }

    private fun mqttPublish(
        buffer: WriteBuffer,
        topic: String,
        payload: Int,
    ) {
        buffer.writeShort(topic.utf8Size().toShort())
        buffer.writeText(topic)
        repeat(payload) { buffer.writeByte((it * 31).toByte()) }
    }

    @Test
    fun minimalLengthPrefixWrittenAfterTheBody() {
        for (payload in listOf(0, 1, 120, 121, 122, 16_000, 16_377, 16_378, 70_000)) {
            val chain = ChainedWriteBuffer(BufferPool(maxPoolSize = 4096, defaultBufferSize = 64))
            val slot = chain.reservePrefix(5)
            mqttPublish(chain, "a/b", payload)
            val remaining = chain.bytesAfter(slot)
            chain.fillPrefix(slot, 1 + variableByteSizeInt(remaining)) {
                it.writeByte(0x30)
                it.writeVariableByteInteger(remaining)
            }
            val expected =
                contiguous {
                    val bodyLength = 2 + 3 + payload
                    it.writeByte(0x30)
                    it.writeVariableByteInteger(bodyLength)
                    mqttPublish(it, "a/b", payload)
                }
            assertContentEquals(expected, chain.handOutBytes(), "payload=$payload")
            assertEquals(expected.size, chain.position())
            chain.release()
        }
    }

    @Test
    fun aSmallPacketWithItsPrefixIsOneSegment() {
        val chain = ChainedWriteBuffer(BufferPool(defaultBufferSize = 4096))
        val slot = chain.reservePrefix(5)
        mqttPublish(chain, "sensors/1", 64)
        val remaining = chain.bytesAfter(slot)
        chain.fillPrefix(slot, 1 + variableByteSizeInt(remaining)) {
            it.writeByte(0x30)
            it.writeVariableByteInteger(remaining)
        }
        assertEquals(1, chain.segmentCount())
        chain.release()
    }

    @Test
    fun nestedPrefixesMatchContiguous() {
        for (body in listOf(0, 5, 13, 14, 15, 40, 200)) {
            val chain = ChainedWriteBuffer(smallPool())
            chain.writeByte(0x55) // bytes before the outer frame
            val outer = chain.reservePrefix(5)
            chain.writeByte(0x01) // inner frame type, before the inner length
            val inner = chain.reservePrefix(4)
            repeat(body) { chain.writeByte(it.toByte()) }
            val innerLength = chain.bytesAfter(inner)
            chain.fillPrefix(inner, variableByteSizeInt(innerLength)) { it.writeVariableByteInteger(innerLength) }
            val outerLength = chain.bytesAfter(outer)
            chain.fillPrefix(outer, 1 + variableByteSizeInt(outerLength)) {
                it.writeByte(0x0F)
                it.writeVariableByteInteger(outerLength)
            }
            val expected =
                contiguous {
                    it.writeByte(0x55)
                    it.writeByte(0x0F)
                    it.writeVariableByteInteger(1 + variableByteSizeInt(body) + body)
                    it.writeByte(0x01)
                    it.writeVariableByteInteger(body)
                    repeat(body) { i -> it.writeByte(i.toByte()) }
                }
            assertContentEquals(expected, chain.handOutBytes(), "body=$body")
            chain.release()
        }
    }

    @Test
    fun prefixMisuseIsRejectedWithTypedFailures() {
        val chain = ChainedWriteBuffer(smallPool())
        val outer = chain.reservePrefix(4)
        val inner = chain.reservePrefix(4)
        chain.writeInt(7)
        assertFailsWith<ChainStateException.PrefixOutOfOrder> { chain.fillPrefix(outer, 1) { it.writeByte(4) } }
        assertFailsWith<ChainStateException.PrefixOpen> { chain.forEachSegment { } }
        assertFailsWith<ChainStateException.PrefixTooLarge> { chain.fillPrefix(inner, 5) { } }
        assertFailsWith<ChainStateException.PrefixLengthMismatch> { chain.fillPrefix(inner, 2) { it.writeByte(4) } }
        assertFailsWith<ChainStateException.PrefixTooLarge> { chain.reservePrefix(17) }
        chain.fillPrefix(inner, 1) { it.writeByte(4) }
        chain.fillPrefix(outer, 1) { it.writeByte(5) }
        assertContentEquals(byteArrayOf(5, 4, 0, 0, 0, 7), chain.handOutBytes())
        chain.release()
    }

    @Test
    fun writingASourceBufferSpansChunksAndConsumesTheSource() {
        val source = BufferFactory.Default.allocate(1000)
        repeat(1000) { source.writeByte((it * 7).toByte()) }
        source.resetForRead()
        source.position(3)
        val chain = ChainedWriteBuffer(smallPool())
        chain.writeByte(9)
        chain.write(source)
        assertEquals(1000, source.position())
        assertEquals(1000, source.limit())
        val expected =
            contiguous {
                it.writeByte(9)
                for (i in 3 until 1000) it.writeByte((i * 7).toByte())
            }
        assertContentEquals(expected, chain.handOutBytes())
        assertEquals(63, chain.segmentCount()) // 998 bytes over 16-byte chunks
        chain.release()
    }

    @Test
    fun absoluteBackPatchAcrossAChunkBoundary() {
        val chain = ChainedWriteBuffer(smallPool())
        repeat(14) { chain.writeByte(0) }
        chain.writeInt(0)
        chain.writeLong(99)
        chain[14] = 0x0A0B0C0D
        val expected =
            contiguous {
                repeat(14) { _ -> it.writeByte(0) }
                it.writeInt(0x0A0B0C0D)
                it.writeLong(99)
            }
        assertContentEquals(expected, chain.handOutBytes())
        chain.release()
    }

    @Test
    fun everyChunkReturnsToThePoolExactlyOnce() {
        val pool = smallPool()
        val chain = ChainedWriteBuffer(pool)
        repeat(100) { chain.writeByte(it.toByte()) }
        val chunks = pool.stats().poolMisses.toInt()
        assertEquals(7, chunks) // ceil(100 / 16)
        assertEquals(0, pool.stats().currentPoolSize)
        chain.release()
        assertEquals(chunks, pool.stats().currentPoolSize, "a leak returns fewer, a double return more")
        chain.release()
        assertEquals(chunks, pool.stats().currentPoolSize, "a second release returns nothing")
        assertEquals(0, chain.position())
        // Reuse: the next message is served from the returned chunks and returns them again.
        repeat(3) {
            repeat(100) { i -> chain.writeByte(i.toByte()) }
            chain.resetForWrite()
            repeat(100) { i -> chain.writeByte(i.toByte()) }
            chain.release()
            assertEquals(chunks, pool.stats().currentPoolSize)
        }
        assertEquals(chunks.toLong(), pool.stats().poolMisses)
    }

    @Test
    fun handedOutSlicesKeepTheirChunksUntilReleased() {
        val pool = smallPool()
        val chain = ChainedWriteBuffer(pool)
        repeat(40) { chain.writeByte(it.toByte()) }
        val slices = mutableListOf<PlatformBuffer>()
        chain.forEachSegment { slices += it.slice() as PlatformBuffer }
        assertEquals(3, slices.size)
        chain.release()
        assertEquals(0, pool.stats().currentPoolSize, "slices still reference every chunk")
        val read = ByteArray(40)
        var offset = 0
        for (slice in slices) {
            val n = slice.remaining()
            slice.readByteArray(n).copyInto(read, offset)
            offset += n
        }
        assertContentEquals(ByteArray(40) { it.toByte() }, read)
        slices.forEach { it.freeNativeMemory() }
        assertEquals(3, pool.stats().currentPoolSize)
    }

    @Test
    fun handOutLeavesTheChainWritable() {
        val chain = ChainedWriteBuffer(smallPool())
        repeat(20) { chain.writeByte(1) }
        assertEquals(2, chain.segmentCount())
        chain.forEachSegment { }
        repeat(20) { chain.writeByte(2) }
        assertContentEquals(ByteArray(20) { 1 } + ByteArray(20) { 2 }, chain.handOutBytes())
        assertTrue(chain.segmentCount() == 3)
        chain.release()
    }
}
