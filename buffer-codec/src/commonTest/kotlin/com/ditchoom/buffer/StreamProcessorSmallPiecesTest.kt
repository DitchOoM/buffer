package com.ditchoom.buffer
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.stream.AutoFillingSuspendingStreamProcessor
import com.ditchoom.buffer.stream.DefaultStreamProcessor
import com.ditchoom.buffer.stream.EndOfStreamException
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.StreamTransform
import com.ditchoom.buffer.stream.SyncToSuspendingProcessor
import com.ditchoom.buffer.stream.append
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A stream bounds the capacity its held pieces pin, whatever the peer's piece sizes: a piece of at most 4 KiB that
 * arrives while something is held is copied into a small tail block and released, so a peer that sends a byte at a time
 * does not make the parser hold one read buffer a byte. The bound, for every pool:
 * held capacity <= 4 x held bytes + the first piece (held as it is when the stream was empty) + one block.
 */
@OptIn(InternalBufferApi::class)
class StreamProcessorSmallPiecesTest {
    private val frameLengths = listOf(3, 0, 100, 1, 600, 20, 7, 150, 5, 130)
    private val data: ByteArray = frames()
    private val splits = listOf(1, 2, 3, 7, 16, 100, 511, 512, 4096, 4097, 9000)

    private fun frames(): ByteArray {
        val out = ArrayList<Byte>()
        frameLengths.forEachIndexed { index, length ->
            for (shift in intArrayOf(24, 16, 8, 0)) out += (length shr shift).toByte()
            repeat(length) { out += (index * 31 + it).toByte() }
        }
        return out.toByteArray()
    }

    private class PieceSource(
        private val pool: BufferPool,
        private val bytes: ByteArray,
        private val pieceSize: Int,
        private val asSegments: Boolean,
    ) {
        val pieces = ArrayList<PlatformBuffer>()
        var next = 0
            private set
        val done get() = next >= bytes.size

        fun nextPiece(): PlatformBuffer {
            val size = minOf(pieceSize, bytes.size - next)
            val buffer = pool.acquire(PIECE_CAPACITY.bytes) as PlatformBuffer
            for (i in 0 until size) buffer.writeByte(bytes[next + i])
            buffer.resetForRead()
            next += size
            pieces += buffer
            return buffer
        }

        fun nextSegments(): ByteSegments = byteSegmentsOfChunk(nextPiece())

        fun feed(into: StreamProcessor) {
            if (asSegments) into.append(nextSegments()) else into.append(nextPiece())
        }

        suspend fun feed(into: com.ditchoom.buffer.stream.SuspendingStreamProcessor) {
            if (asSegments) into.append(nextSegments()) else into.append(nextPiece())
        }
    }

    private fun pools(): List<Pair<String, BufferPool>> =
        listOf(
            "single-threaded" to BufferPool(),
            "multi-threaded" to BufferPool(threadingMode = ThreadingMode.MultiThreaded),
            "io" to BufferPool.io,
        )

    private fun allowance(pool: BufferPool): Int {
        val block = pool.acquire(MIN_PIECE.bytes)
        val capacity = (block as PlatformBuffer).capacity
        pool.release(block)
        return PIECE_CAPACITY + maxOf(capacity, MAX_BLOCK)
    }

    private fun assertBounded(
        processor: DefaultStreamProcessor,
        allowance: Int,
        where: String,
    ) {
        val held = processor.available()
        val capacity = processor.heldCapacity()
        assertTrue(
            capacity <= 4 * held + allowance,
            "$where: $held bytes held pin $capacity bytes of capacity, more than 4 x held + $allowance",
        )
    }

    private fun checkFrame(
        index: Int,
        body: ReadBuffer,
    ) {
        val length = frameLengths[index]
        assertEquals(length, body.remaining(), "frame $index length")
        val expected = ByteArray(length) { (index * 31 + it).toByte() }
        assertContentEquals(expected, ByteArray(length) { body.readByte() }, "frame $index bytes")
    }

    private fun free(buffer: ReadBuffer) = (buffer as PlatformBuffer).freeNativeMemory()

    private fun parse(
        processor: StreamProcessor,
        kept: MutableList<ReadBuffer>,
    ) {
        while (processor.available() >= Int.SIZE_BYTES) {
            val length = processor.peekInt()
            if (processor.available() < Int.SIZE_BYTES + length) return
            processor.skip(Int.SIZE_BYTES)
            kept += processor.readBuffer(length)
        }
    }

    private fun finishChecks(
        kept: List<ReadBuffer>,
        source: PieceSource,
    ) {
        assertEquals(frameLengths.size, kept.size, "frames parsed")
        kept.forEachIndexed { i, body -> checkFrame(i, body) }
        kept.forEach { free(it) }
        // Every piece went back to its pool: a pooled buffer refuses use once freed.
        source.pieces.forEachIndexed { i, piece ->
            assertFailsWith<IllegalStateException>("piece $i is returned") { piece.writeByte(0) }
        }
    }

    @Test
    fun aMessageFedAPieceAtATimeHoldsABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (asSegments in listOf(true, false)) {
                    val openBefore = openSegmentCount()
                    val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                    val source = PieceSource(pool, data, 1, asSegments)
                    val kept = ArrayList<ReadBuffer>()
                    val limit = allowance(pool)
                    while (!source.done) {
                        source.feed(processor)
                        assertBounded(processor, limit, "sync $name segments=$asSegments at ${source.next}")
                        parse(processor, kept)
                    }
                    assertEquals(0, processor.available())
                    // Slices handed out stay valid after the processor is gone.
                    processor.release()
                    finishChecks(kept, source)
                    assertEquals(openBefore, openSegmentCount(), "$name segments=$asSegments: handles")
                }
            }
        }

    @Test
    fun aMessageHeldWholeUntilTheEndHoldsABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (asSegments in listOf(true, false)) {
                    val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                    val source = PieceSource(pool, data, 1, asSegments)
                    while (!source.done) source.feed(processor)
                    assertEquals(data.size, processor.available())
                    assertBounded(processor, allowance(pool), "sync $name segments=$asSegments, nothing read")
                    val kept = ArrayList<ReadBuffer>()
                    parse(processor, kept)
                    processor.release()
                    finishChecks(kept, source)
                }
            }
        }

    @Test
    fun theSuspendingProcessorHoldsABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (asSegments in listOf(true, false)) {
                    val inner = StreamProcessor.create(pool) as DefaultStreamProcessor
                    val processor = SyncToSuspendingProcessor(inner)
                    val source = PieceSource(pool, data, 1, asSegments)
                    val kept = ArrayList<ReadBuffer>()
                    val limit = allowance(pool)
                    while (!source.done) {
                        source.feed(processor)
                        assertBounded(inner, limit, "suspending $name segments=$asSegments at ${source.next}")
                        while (processor.available() >= Int.SIZE_BYTES) {
                            val length = processor.peekInt()
                            if (processor.available() < Int.SIZE_BYTES + length) break
                            processor.skip(Int.SIZE_BYTES)
                            kept += processor.readBuffer(length)
                        }
                    }
                    processor.release()
                    finishChecks(kept, source)
                }
            }
        }

    @Test
    fun theAutoFillingProcessorHoldsABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (asSegments in listOf(true, false)) {
                    val inner = StreamProcessor.create(pool) as DefaultStreamProcessor
                    val source = PieceSource(pool, data, 1, asSegments)
                    val limit = allowance(pool)
                    val processor =
                        AutoFillingSuspendingStreamProcessor(SyncToSuspendingProcessor(inner)) { self ->
                            if (source.done) throw EndOfStreamException()
                            source.feed(self)
                            assertBounded(inner, limit, "auto-filling $name segments=$asSegments at ${source.next}")
                        }
                    val kept = ArrayList<ReadBuffer>()
                    repeat(frameLengths.size) {
                        val length = processor.readInt()
                        kept += processor.readBuffer(length)
                    }
                    processor.release()
                    finishChecks(kept, source)
                }
            }
        }

    @Test
    fun aTransformsOutputHoldsABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (asSegments in listOf(true, false)) {
                    var seen = 0
                    val inner =
                        DefaultStreamProcessor(
                            pool,
                            ByteOrder.BIG_ENDIAN,
                            StreamTransform.observing { seen += it.remaining() },
                        )
                    val source = PieceSource(pool, data, 1, asSegments)
                    val kept = ArrayList<ReadBuffer>()
                    val limit = allowance(pool)
                    while (!source.done) {
                        source.feed(inner)
                        assertBounded(inner, limit, "transform $name segments=$asSegments at ${source.next}")
                        parse(inner, kept)
                    }
                    assertEquals(data.size, seen)
                    inner.release()
                    finishChecks(kept, source)
                }
            }
        }

    @Test
    fun theIoPoolHoldsTinyPiecesInItsSmallClasses() =
        runTest {
            val pool = BufferPool.io
            val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
            val source = PieceSource(pool, data, 1, asSegments = false)
            val kept = ArrayList<ReadBuffer>()
            while (!source.done) {
                source.feed(processor)
                val blocks = processor.heldCapacity() - PIECE_CAPACITY
                assertTrue(blocks <= 4 * processor.available() + MIN_BLOCK, "blocks pin $blocks for ${processor.available()} bytes")
            }
            parse(processor, kept)
            processor.release()
            finishChecks(kept, source)
        }

    @Test
    fun theSameFramesParseAtEverySplit() =
        runTest {
            for ((name, pool) in pools()) {
                for (size in splits) {
                    for (asSegments in listOf(true, false)) {
                        val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                        val source = PieceSource(pool, data, size, asSegments)
                        val kept = ArrayList<ReadBuffer>()
                        while (!source.done) {
                            source.feed(processor)
                            parse(processor, kept)
                        }
                        assertEquals(0, processor.available(), "$name split $size segments=$asSegments")
                        processor.release()
                        finishChecks(kept, source)
                    }
                }
            }
        }

    @Test
    fun aLargePieceIsHeldAsItIsAndASmallOneIsCopied() =
        runTest {
            for ((name, pool) in pools()) {
                val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                val head = pool.acquire(PIECE_CAPACITY.bytes) as PlatformBuffer
                head.writeByte(1)
                head.resetForRead()
                processor.append(head)

                val large = pool.acquire(PIECE_CAPACITY.bytes) as PlatformBuffer
                repeat(LARGE) { large.writeByte(2) }
                large.resetForRead()
                processor.append(large)

                val small = pool.acquire(PIECE_CAPACITY.bytes) as PlatformBuffer
                repeat(MIN_PIECE) { small.writeByte(3) }
                small.resetForRead()
                processor.append(small)

                assertEquals(1 + LARGE + MIN_PIECE, processor.available(), name)
                processor.skip(1)
                // The large piece is the stream's own chunk, not a copy.
                assertSame(large, processor.readBuffer(LARGE), "$name: a large piece keeps its identity")
                // The small one was copied: what is read is not the piece.
                val copied = processor.readBuffer(MIN_PIECE)
                assertTrue(copied !== small, "$name: a small piece is copied")
                assertEquals(3, copied.readByte())
                free(copied)
                free(large)
                processor.release()
            }
        }

    @Test
    fun aLargeRunOfSegmentsIsSharedAndASmallOneIsCopied() =
        runTest {
            val processor = StreamProcessor.create(BufferPool.io) as DefaultStreamProcessor
            var released = 0
            val runOf = { size: Int, value: Byte ->
                val buffer = BufferFactory.managed().allocate(size.bytes)
                repeat(size) { buffer.writeByte(value) }
                buffer.resetForRead()
                buffer
            }
            processor.append(foreignByteSegments(listOf(runOf(1, 1))) { released++ })
            val large = runOf(LARGE, 2)
            processor.append(foreignByteSegments(listOf(large)) { released++ })
            val small = runOf(MIN_PIECE, 3)
            processor.append(foreignByteSegments(listOf(small)) { released++ })
            // The small run is released at the append (its bytes are copied), the others when read past.
            assertEquals(1, released, "only the small run is released at the append")
            large.position(0)
            large.writeByte(9)
            processor.skip(1)
            val segments = processor.readSegments(LARGE)
            var first = 0.toByte()
            segments.forEachRun { first = it.readByte() }
            assertEquals(9, first, "a large run is read in place")
            segments.close()
            assertEquals(MIN_PIECE, processor.available())
            processor.release()
            assertEquals(3, released)
        }

    @Test
    fun aWholeMessageInOnePieceIsHeldAsItIs() =
        runTest {
            for ((name, pool) in pools()) {
                val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                val piece = pool.acquire(PIECE_CAPACITY.bytes) as PlatformBuffer
                piece.writeByte(7)
                piece.resetForRead()
                processor.append(piece)
                assertEquals(PIECE_CAPACITY, processor.heldCapacity(), "$name: the first piece is held as it is")
                assertEquals(7, processor.readByte())
                assertEquals(0, processor.heldCapacity())
                processor.release()
            }
        }

    private companion object {
        const val PIECE_CAPACITY = 64 * 1024
        const val MAX_BLOCK = 16 * 1024
        const val MIN_BLOCK = 256
        const val MIN_PIECE = 64
        const val LARGE = 5000
    }
}
