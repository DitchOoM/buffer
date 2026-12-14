package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainStateException
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.NativeLinkWrites
import com.ditchoom.buffer.pool.runCountOf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * [ChainedWriteBuffer]: every hand-out is compared byte-for-byte with the same operations
 * written into one contiguous buffer. Chunks are 16 bytes so every boundary is crossed.
 */
@OptIn(InternalBufferApi::class)
class ChainedWriteBufferTests {
    private fun smallPool(maxPoolSize: Int = 4096) = BufferPool(maxPoolSize = maxPoolSize, defaultBufferSize = 16.bytes)

    private fun contiguous(
        byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
        block: (WriteBuffer) -> Unit,
    ): ByteArray {
        val buffer = BufferFactory.managed().allocate((1 shl 20).bytes, byteOrder)
        block(buffer)
        buffer.resetForRead()
        return buffer.readByteArray(buffer.remaining())
    }

    // The runs the last hand-out held: sealing empties the chain, so it cannot be asked afterwards.
    private var lastRuns = 0

    private fun ChainedWriteBuffer.handOutBytes(): ByteArray {
        val size = position()
        val segments = (seal() as ChainSeal.Fits).segments
        lastRuns = segments.runCountOf()
        val out = BufferFactory.managed().allocate(size.bytes)
        segments.forEachRun { segment -> out.write(segment) }
        segments.close()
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
                val expected = contiguous(order) { primitives(it, lead) }
                assertContentEquals(expected, chain.handOutBytes(), "$order lead=$lead")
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
            val text = "x".repeat(lead) + ("" + Char(0xD800)) + "y" + ("" + Char(0xDC00)) + "z".repeat(lead) + ("" + Char(0xD83D))
            val chain = ChainedWriteBuffer(smallPool())
            chain.writeText(text, Utf8.Lenient)
            assertContentEquals(contiguous { it.writeText(text, Utf8.Lenient) }, chain.handOutBytes(), "lead=$lead")
            chain.release()
        }
    }

    @Test
    fun everyNativeLinkWriteStrategyMatchesContiguous() {
        val text = "ab\u00e9" + "x".repeat(40) + ("\u4e16\uD83D\uDE00" + Char(0xD800) + "z").repeat(200) + "\u00ff".repeat(30)
        val expected =
            contiguous {
                it.writeInt(7)
                it.sizedFrame(3) { writeText(text, Utf8.Lenient) }
                it.writeLong(-2L)
            }
        for (writes in NativeLinkWrites.entries) {
            val chain = ChainedWriteBuffer(smallPool())
            chain.nativeWrites = writes
            chain.writeInt(7)
            chain.frame(3) { writeText(text, Utf8.Lenient) }
            chain.writeLong(-2L)
            assertContentEquals(expected, chain.handOutBytes(), "$writes")
            chain.release()
        }
        // Text longer than any stage fills each link before the next: the same links either way.
        val long = "\u00e9a".repeat(5000) + "\u4e16\uD83D\uDE00".repeat(3000)
        val links =
            NativeLinkWrites.entries.map { writes ->
                val chain = ChainedWriteBuffer(BufferPool(maxPoolSize = 64, defaultBufferSize = 4096.bytes))
                chain.nativeWrites = writes
                chain.writeText(long, Utf8.Lenient)
                val segments = (chain.seal() as ChainSeal.Fits).segments
                segments.runCountOf().also { segments.close() }
            }
        assertEquals(1, links.distinct().size, "links per strategy $links")
    }

    @Test
    fun surrogatesAtEveryOffsetAroundTheTextWindowMatchContiguous() {
        // The chain encodes text 512 chars at a time; pairs and lone surrogates land on that edge.
        for (lead in 505..516) {
            val text = "a".repeat(lead) + ("😀" + Char(0xD800) + "b" + Char(0xDC00)) + "😀".repeat(300) + ("é" + Char(0xD83D))
            for (input in listOf<CharSequence>(text, StringBuilder(text))) {
                val chain = ChainedWriteBuffer(smallPool())
                chain.writeText(input, Utf8.Lenient)
                val expected = contiguous { it.writeText(text, Utf8.Lenient) }
                assertContentEquals(expected, chain.handOutBytes(), "lead=$lead ${input::class.simpleName}")
                chain.release()
            }
        }
    }

    @Test
    fun strictRejectionWritesNothing() {
        val chain = ChainedWriteBuffer(smallPool())
        chain.writeText("prefix that spans chunks")
        val before = chain.position()
        val failure =
            assertFailsWith<MalformedTextException.UnpairedSurrogate> {
                chain.writeText("ok ok ok ok ok ok ok ${Char(0xD800)} tail", Utf8.Strict)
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
            val chain = ChainedWriteBuffer(BufferPool(maxPoolSize = 4096, defaultBufferSize = 64.bytes))
            val slot = chain.reserve(5)
            mqttPublish(chain, "a/b", payload)
            val remaining = chain.bytesAfter(slot)
            chain.settle(slot, 1 + variableByteSizeInt(remaining)) {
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
            chain.release()
        }
    }

    @Test
    fun aSmallPacketWithItsPrefixIsOneSegment() {
        val chain = ChainedWriteBuffer(BufferPool(defaultBufferSize = 4096.bytes))
        val slot = chain.reserve(5)
        mqttPublish(chain, "sensors/1", 64)
        val remaining = chain.bytesAfter(slot)
        chain.settle(slot, 1 + variableByteSizeInt(remaining)) {
            it.writeByte(0x30)
            it.writeVariableByteInteger(remaining)
        }
        assertEquals(1, chain.links())
        chain.release()
    }

    @Test
    fun nestedPrefixesMatchContiguous() {
        for (body in listOf(0, 5, 13, 14, 15, 40, 200)) {
            val chain = ChainedWriteBuffer(smallPool())
            chain.writeByte(0x55) // bytes before the outer frame
            val outer = chain.reserve(5)
            chain.writeByte(0x01) // inner frame type, before the inner length
            val inner = chain.reserve(4)
            repeat(body) { chain.writeByte(it.toByte()) }
            val innerLength = chain.bytesAfter(inner)
            chain.settle(inner, variableByteSizeInt(innerLength)) { it.writeVariableByteInteger(innerLength) }
            val outerLength = chain.bytesAfter(outer)
            chain.settle(outer, 1 + variableByteSizeInt(outerLength)) {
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

    // A frame of [type], a varint length, then [body]; the chain settles the prefix after the body.
    private fun ChainedWriteBuffer.frame(
        type: Int,
        body: ChainedWriteBuffer.() -> Unit,
    ) {
        val slot = reserve(5)
        body()
        val length = bytesAfter(slot)
        settle(slot, 1 + variableByteSizeInt(length)) {
            it.writeByte(type.toByte())
            it.writeVariableByteInteger(length)
        }
    }

    private fun WriteBuffer.sizedFrame(
        type: Int,
        body: WriteBuffer.() -> Unit,
    ) {
        val scratch = BufferFactory.managed().allocate((1 shl 16).bytes)
        scratch.body()
        scratch.resetForRead()
        writeByte(type.toByte())
        writeVariableByteInteger(scratch.remaining())
        write(scratch)
    }

    @Test
    fun stackedPrefixesWithASiblingFrameMatchContiguous() {
        // Frames 1 and 2 open with nothing between them (their gaps stack); frame 3 follows bytes
        // inside frame 2, so settling it moves the run that holds both stacked gaps' body.
        for (link in listOf(16, 64, 4096)) {
            for (body in listOf(0, 3, 15, 40, 300)) {
                val chain = ChainedWriteBuffer(BufferPool(maxPoolSize = 4096, defaultBufferSize = link.bytes))
                chain.writeByte(0x55)
                chain.frame(1) {
                    frame(2) {
                        repeat(body) { writeByte(it.toByte()) }
                        frame(3) { repeat(body / 2 + 1) { writeByte((it + 7).toByte()) } }
                        writeByte(0x66)
                    }
                    frame(4) { frame(5) { frame(6) { writeByte(0x77) } } }
                }
                val expected =
                    contiguous {
                        it.writeByte(0x55)
                        it.sizedFrame(1) {
                            sizedFrame(2) {
                                repeat(body) { writeByte(it.toByte()) }
                                sizedFrame(3) { repeat(body / 2 + 1) { writeByte((it + 7).toByte()) } }
                                writeByte(0x66)
                            }
                            sizedFrame(4) { sizedFrame(5) { sizedFrame(6) { writeByte(0x77) } } }
                        }
                    }
                assertContentEquals(expected, chain.handOutBytes(), "link=$link body=$body")
                chain.release()
            }
        }
    }

    @Test
    fun prefixMisuseIsRejectedWithTypedFailures() {
        val chain = ChainedWriteBuffer(smallPool())
        val outer = chain.reserve(4)
        val inner = chain.reserve(4)
        chain.writeInt(7)
        assertFailsWith<ChainStateException.PrefixOutOfOrder> { chain.settle(outer, 1) { it.writeByte(4) } }
        assertFailsWith<ChainStateException.PrefixOpen> { chain.seal() }
        assertFailsWith<ChainStateException.PrefixTooLarge> { chain.settle(inner, 5) { } }
        assertFailsWith<ChainStateException.PrefixLengthMismatch> { chain.settle(inner, 2) { it.writeByte(4) } }
        assertFailsWith<ChainStateException.PrefixOverrun> { chain.settle(inner, 1) { it.writeShort(0x0404) } }
        assertFailsWith<ChainStateException.PrefixOverrun> { chain.settle(inner, 2) { it.writeText("abc") } }
        assertFailsWith<ChainStateException.NotAtEnd> { chain.settle(inner, 1) { chain.reserve(1) } }
        assertFailsWith<ChainStateException.PrefixTooLarge> { chain.reserve(17) }
        chain.settle(inner, 1) { it.writeByte(4) }
        chain.settle(outer, 1) { it.writeByte(5) }
        assertContentEquals(byteArrayOf(5, 4, 0, 0, 0, 7), chain.handOutBytes())
        chain.release()
    }

    @Test
    fun writingASourceBufferSpansChunksAndConsumesTheSource() {
        val source = BufferFactory.Default.allocate(1000.bytes)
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
        assertEquals(63, lastRuns) // 998 bytes over 16-byte chunks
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
    fun linksAreLentNotRetained() {
        // One owner: release returns every link at once; nothing a consumer did during the
        // hand-out keeps a link out of the pool (no public retain, so no leak to find later).
        val pool = smallPool()
        val chain = ChainedWriteBuffer(pool)
        repeat(40) { chain.writeByte(it.toByte()) }
        val read = BufferFactory.managed().allocate(40.bytes)
        val segments = (chain.seal() as ChainSeal.Fits).segments
        segments.forEachRun { read.write(it) }
        segments.close()
        assertEquals(3, pool.stats().currentPoolSize)
        read.resetForRead()
        assertContentEquals(ByteArray(40) { it.toByte() }, read.readByteArray(40))
    }

    @Test
    fun aSealedChainIsEmptyAndWritableAgain() {
        val pool = smallPool()
        val chain = ChainedWriteBuffer(pool)
        repeat(20) { chain.writeByte(1) }
        assertEquals(2, chain.links())
        assertEquals(0, chain.position(), "the runs moved out with the seal")
        repeat(20) { chain.writeByte(2) }
        assertContentEquals(ByteArray(20) { 2 }, chain.handOutBytes())
        chain.resetForWrite()
        repeat(20) { chain.writeByte(3) }
        assertContentEquals(ByteArray(20) { 3 }, chain.handOutBytes())
        chain.release()
        assertEquals(pool.stats().poolMisses.toInt(), pool.stats().currentPoolSize, "every link is back")
    }

    @Test
    fun sealedSegmentsOutliveTheChainsNextValue() {
        val chain = ChainedWriteBuffer(smallPool())
        repeat(40) { chain.writeByte(7) }
        val first = (chain.seal() as ChainSeal.Fits).segments
        repeat(40) { chain.writeByte(9) }
        val second = (chain.seal() as ChainSeal.Fits).segments
        val bytes = ArrayList<Byte>()
        first.forEachRun { run -> while (run.hasRemaining()) bytes += run.readByte() }
        second.forEachRun { run -> while (run.hasRemaining()) bytes += run.readByte() }
        assertEquals(List(40) { 7.toByte() } + List(40) { 9.toByte() }, bytes)
        first.close()
        second.close()
    }

    @Test
    fun bytesPastTheBoundAreCountedNotKept() {
        val pool = smallPool()
        val chain = ChainedWriteBuffer(pool, maxBytes = 40.bytes)
        repeat(1000) { chain.writeByte(it.toByte()) }
        chain.writeText("é".repeat(100))
        val seal = chain.seal()
        assertTrue(seal is ChainSeal.TooLarge)
        assertEquals(1200, seal.needed)
        assertEquals(40, seal.max)
        assertTrue(pool.stats().poolMisses <= 4, "past the bound one link is reused, not one per 16 bytes")
        assertEquals(0, chain.position(), "nothing is kept: the chain is empty again")
        assertEquals(pool.stats().poolMisses.toInt(), pool.stats().currentPoolSize)
    }

    @Test
    fun aPrimitiveThatDoesNotFitStartsTheNextLink() {
        val chain = ChainedWriteBuffer(smallPool())
        repeat(13) { chain.writeByte(0) }
        chain.writeLong(0x0102030405060708L) // 3 bytes left: the link ends short
        val sizes = mutableListOf<Int>()
        val segments = (chain.seal() as ChainSeal.Fits).segments
        segments.forEachRun { sizes += it.remaining() }
        assertEquals(listOf(13, 8), sizes)
        segments.close()
    }

    @Test
    fun aNestedGapInsideALinkIsClosedNotSplit() {
        val chain = ChainedWriteBuffer(BufferPool(defaultBufferSize = 4096.bytes))
        val outer = chain.reserve(9)
        chain.writeByte(0x00) // inner frame type
        val inner = chain.reserve(8)
        repeat(100) { chain.writeByte(it.toByte()) }
        val innerLength = chain.bytesAfter(inner)
        chain.settle(inner, 1) { it.writeByte(innerLength.toByte()) }
        val outerLength = chain.bytesAfter(outer)
        chain.settle(outer, 2) {
            it.writeByte(0x0A)
            it.writeByte(outerLength.toByte())
        }
        val expected = byteArrayOf(0x0A, 102, 0x00, 100) + ByteArray(100) { it.toByte() }
        assertContentEquals(expected, chain.handOutBytes())
        assertEquals(1, lastRuns)
        chain.release()
    }

    @Test
    fun aGapWhoseSmallerSideIsOverTheLimitSplitsTheLinkInstead() {
        val chain = ChainedWriteBuffer(BufferPool(defaultBufferSize = 4096.bytes))
        chain.gapCloseLimit = 50
        repeat(60) { chain.writeByte(7) }
        val inner = chain.reserve(4)
        repeat(100) { chain.writeByte(it.toByte()) }
        chain.settle(inner, 1) { it.writeByte(100) }
        val expected = ByteArray(60) { 7 } + byteArrayOf(100) + ByteArray(100) { it.toByte() }
        assertContentEquals(expected, chain.handOutBytes())
        assertEquals(2, lastRuns)
        chain.release()
    }

    @Test
    fun theSmallerSideMovesSoTheBodyStaysPut() {
        val chain = ChainedWriteBuffer(BufferPool(defaultBufferSize = 4096.bytes))
        chain.gapCloseLimit = 50
        chain.writeByte(7) // one byte before the gap, a hundred after: the one byte moves
        val inner = chain.reserve(4)
        repeat(100) { chain.writeByte(it.toByte()) }
        chain.settle(inner, 1) { it.writeByte(100) }
        assertContentEquals(byteArrayOf(7, 100) + ByteArray(100) { it.toByte() }, chain.handOutBytes())
        assertEquals(1, lastRuns)
        chain.release()
    }

    @Test
    fun aBorrowedLinkIsHandedOutUncopiedBetweenOwnedBytes() {
        val pool = smallPool()
        val source = BufferFactory.Default.allocate(100.bytes)
        repeat(100) { source.writeByte(it.toByte()) }
        source.resetForRead()
        val chain = ChainedWriteBuffer(pool)
        chain.writeByte(-1)
        chain.linkBorrowed(source)
        chain.writeByte(-2)
        assertEquals(0, source.remaining())
        assertEquals(102, chain.position())
        assertContentEquals(byteArrayOf(-1) + ByteArray(100) { it.toByte() } + byteArrayOf(-2), chain.handOutBytes())
        assertEquals(3, lastRuns)
        chain.release()
        assertEquals(1, pool.stats().currentPoolSize)
    }

    @Test
    fun aSeekBackPatchAcrossALinkBoundaryThenAppendMatchesContiguous() {
        fun encode(buffer: WriteBuffer) {
            buffer.writeByte(1)
            val lengthAt = buffer.position()
            buffer.writeInt(0) // placeholder, as a generated codec writes a fixed-width length
            val bodyAt = buffer.position()
            buffer.writeText("body ü€😀 across links")
            val end = buffer.position()
            buffer.position(lengthAt)
            buffer.writeInt(end - bodyAt)
            buffer.position(end)
            buffer.writeLong(-7)
        }
        for (lead in 0..17) {
            val chain = ChainedWriteBuffer(smallPool())
            repeat(lead) { chain.writeByte(9) }
            encode(chain)
            val expected =
                contiguous {
                    repeat(lead) { _ -> it.writeByte(9) }
                    encode(it)
                }
            assertContentEquals(expected, chain.handOutBytes(), "lead=$lead")
            chain.release()
        }
    }

    @Test
    fun seeksPastTheEndOrNegativeAreRefused() {
        val chain = ChainedWriteBuffer(smallPool())
        repeat(20) { chain.writeByte(1) }
        assertFailsWith<BufferOverflowException> { chain.position(21) }
        assertFailsWith<IllegalArgumentException> { chain.position(-1) }
        chain.position(18)
        assertFailsWith<ChainStateException.NotAtEnd> { chain.reserve(2) }
        chain.writeShort(0x0203)
        assertFailsWith<IndexOutOfBoundsException> {
            chain.writeByte(4)
            chain.position() // the staged byte reaches its place, which is past the end
            chain.position(20)
        }
        chain.release()
    }
}

@OptIn(InternalBufferApi::class)
private fun ChainedWriteBuffer.links(): Int =
    when (val seal = seal()) {
        is ChainSeal.Fits -> seal.segments.runCountOf().also { seal.segments.close() }
        is ChainSeal.TooLarge -> error("too large")
    }
