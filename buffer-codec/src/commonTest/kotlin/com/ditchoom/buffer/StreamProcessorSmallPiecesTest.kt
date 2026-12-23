package com.ditchoom.buffer
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.pool.segmentsAppendShared
import com.ditchoom.buffer.pool.segmentsBegin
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
import kotlin.test.fail

/**
 * A stream bounds the memory its held pieces pin, whatever the peer's piece sizes. A piece that arrives while something
 * is held is kept as it is when it pins, with 64 bytes for the object holding it, at most 4 x its bytes; otherwise it is copied into a
 * tail block and released. For every pool and every piece size:
 * held capacity <= 16 x held bytes + the first piece (held as it is when the stream was empty) + two 16 KiB blocks.
 */
@OptIn(InternalBufferApi::class)
class StreamProcessorSmallPiecesTest {
    private val frameCycle = listOf(3, 0, 100, 1, 600, 20, 7, 150, 5, 130)
    private val cycleBytes = frameCycle.sumOf { Int.SIZE_BYTES + it }
    private val frameLengths = List(CYCLES) { frameCycle }.flatten()
    private val data: ByteArray = frames()

    // Pieces of at most TINY_PIECE bytes number in the thousands over the whole data, and a piece costs 8 us on the
    // unoptimised Kotlin/Native test binary: two cycles of frames are enough for them (every frame length and offset in a
    // cycle, and the wrap into the next). A cycle is 1056 bytes, which 1, 2 and 3 divide, so a second cycle meets those
    // pieces in the same places: they get one.
    private val oneCycle: ByteArray = data.copyOf(cycleBytes)
    private val shortData: ByteArray = data.copyOf(2 * cycleBytes)

    private fun dataFor(pieceSize: Int): ByteArray =
        when {
            pieceSize <= 3 && cycleBytes % pieceSize == 0 -> oneCycle
            pieceSize <= TINY_PIECE -> shortData
            else -> data
        }

    private val splits = listOf(1, 2, 3, 7, 16, 31, 32, 100, 511, 512, 1200, 1400, 4096, 4097, 9000)

    private fun frames(): ByteArray {
        val out = ArrayList<Byte>()
        frameLengths.forEachIndexed { index, length ->
            for (shift in intArrayOf(24, 16, 8, 0)) out += (length shr shift).toByte()
            repeat(length) { out += (index * 31 + it).toByte() }
        }
        return out.toByteArray()
    }

    /** What a piece pins: exactly its bytes, or the 64 KiB run a socket reads into. */
    private enum class Capacity { Exact, Run }

    private class PieceSource(
        private val pool: BufferPool,
        private val bytes: ByteArray,
        private val pieceSize: Int,
        private val asSegments: Boolean,
        private val capacity: Capacity = Capacity.Run,
    ) {
        val pooled get() = capacity == Capacity.Run

        val pieces = ArrayList<PlatformBuffer>()
        var next = 0
            private set
        val done get() = next >= bytes.size
        val total get() = bytes.size

        fun nextPiece(): PlatformBuffer {
            val size = minOf(pieceSize, bytes.size - next)
            val buffer =
                when (capacity) {
                    Capacity.Run -> pool.acquire(PIECE_CAPACITY.bytes) as PlatformBuffer
                    Capacity.Exact -> BufferFactory.Default.allocate(size.bytes)
                }
            buffer.writeBytes(bytes, next, size)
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
        val block = pool.acquire(1.bytes)
        val capacity = (block as PlatformBuffer).capacity
        pool.release(block)
        return PIECE_CAPACITY + 2 * maxOf(capacity, MAX_BLOCK)
    }

    private fun assertBounded(
        processor: DefaultStreamProcessor,
        allowance: Int,
        where: String,
    ) {
        val held = processor.available()
        val capacity = processor.heldCapacity()
        // The message only when it is needed: this runs after every piece.
        if (capacity > 16 * held + allowance) {
            fail("$where: $held bytes held pin $capacity bytes of capacity, more than 16 x held + $allowance")
        }
    }

    private fun checkFrame(
        index: Int,
        body: ReadBuffer,
    ) {
        val length = frameLengths[index]
        assertEquals(length, body.remaining(), "frame $index length")
        val expected = ByteArray(length) { (index * 31 + it).toByte() }
        assertContentEquals(expected, body.readByteArray(length), "frame $index bytes")
    }

    private fun free(buffer: ReadBuffer) = (buffer as PlatformBuffer).freeNativeMemory()

    private fun parse(
        processor: StreamProcessor,
        kept: MutableList<ReadBuffer>,
        pooled: Boolean = true,
    ) {
        while (processor.available() >= Int.SIZE_BYTES) {
            val length = processor.peekInt()
            if (processor.available() < Int.SIZE_BYTES + length) return
            processor.skip(Int.SIZE_BYTES)
            if (pooled) {
                kept += processor.readBuffer(length)
            } else {
                // A slice of a piece that is not pooled can be freed with the piece on some platforms: read it in place.
                processor.readBufferScoped(length) { checkFrame(kept.size, this) }
                kept += ReadBuffer.EMPTY_BUFFER
            }
        }
    }

    private fun finishChecks(
        kept: List<ReadBuffer>,
        source: PieceSource,
    ) {
        assertEquals(source.total / cycleBytes * frameCycle.size, kept.size, "frames parsed")
        if (source.pooled) kept.forEachIndexed { i, body -> checkFrame(i, body) }
        if (source.pooled) kept.forEach { free(it) }
        // Every pooled piece went back to its pool: a pooled buffer refuses use once freed. Refusing throws, which is slow on
        // JS and Native, so the data for tiny pieces is kept short instead of checking only some of them.
        if (source.pooled) {
            source.pieces.forEachIndexed { i, piece ->
                assertFailsWith<IllegalStateException>("piece $i is returned") { piece.writeByte(0) }
            }
        }
    }

    @Test
    fun aMessageFedAPieceAtATimeHoldsABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (asSegments in listOf(true, false)) {
                    val openBefore = openSegmentCount()
                    val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                    val source = PieceSource(pool, shortData, 1, asSegments)
                    val kept = ArrayList<ReadBuffer>()
                    val limit = allowance(pool)
                    while (!source.done) {
                        source.feed(processor)
                        assertBounded(processor, limit, "sync $name segments=$asSegments at ${source.next}")
                        parse(processor, kept, source.pooled)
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
                    val source = PieceSource(pool, shortData, 1, asSegments)
                    while (!source.done) source.feed(processor)
                    assertEquals(shortData.size, processor.available())
                    assertBounded(processor, allowance(pool), "sync $name segments=$asSegments, nothing read")
                    val kept = ArrayList<ReadBuffer>()
                    parse(processor, kept, source.pooled)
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
                    val source = PieceSource(pool, shortData, 1, asSegments)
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
                    val source = PieceSource(pool, shortData, 1, asSegments)
                    val limit = allowance(pool)
                    val processor =
                        AutoFillingSuspendingStreamProcessor(SyncToSuspendingProcessor(inner)) { self ->
                            if (source.done) throw EndOfStreamException()
                            source.feed(self)
                            assertBounded(inner, limit, "auto-filling $name segments=$asSegments at ${source.next}")
                        }
                    val kept = ArrayList<ReadBuffer>()
                    repeat(shortData.size / cycleBytes * frameCycle.size) {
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
                    val source = PieceSource(pool, shortData, 1, asSegments)
                    val kept = ArrayList<ReadBuffer>()
                    val limit = allowance(pool)
                    while (!source.done) {
                        source.feed(inner)
                        assertBounded(inner, limit, "transform $name segments=$asSegments at ${source.next}")
                        parse(inner, kept, source.pooled)
                    }
                    assertEquals(shortData.size, seen)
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
            val source = PieceSource(pool, shortData, 1, asSegments = false)
            val kept = ArrayList<ReadBuffer>()
            while (!source.done) {
                source.feed(processor)
                val blocks = processor.heldCapacity() - PIECE_CAPACITY
                assertTrue(blocks <= 5 * processor.available() + MIN_BLOCK, "blocks pin $blocks for ${processor.available()} bytes")
                parse(processor, kept, source.pooled)
            }
            processor.release()
            finishChecks(kept, source)
        }

    @Test
    fun everyPieceSizeHoldsABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (capacity in Capacity.entries) {
                    for (size in splits) {
                        for (asSegments in listOf(true, false)) {
                            val where = "$name $capacity pieces of $size segments=$asSegments"
                            val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                            val source = PieceSource(pool, dataFor(size), size, asSegments, capacity)
                            val limit = allowance(pool)
                            val kept = ArrayList<ReadBuffer>()
                            while (!source.done) {
                                source.feed(processor)
                                assertBounded(processor, limit, "$where at ${source.next}")
                                // Read only now and then, so a long stretch of pieces is held at once.
                                if (source.next % READ_EVERY < size) parse(processor, kept, source.pooled)
                            }
                            parse(processor, kept, source.pooled)
                            assertEquals(0, processor.available(), where)
                            processor.release()
                            finishChecks(kept, source)
                        }
                    }
                }
            }
        }

    @Test
    fun smallAndLargePiecesAlternatingHoldABoundedCapacity() =
        runTest {
            for ((name, pool) in pools()) {
                for (large in listOf(MIN_HELD_MINUS_ONE, MIN_HELD, 32, 100, LARGE)) {
                    for (asSegments in listOf(true, false)) {
                        val where = "$name 1 byte and $large bytes alternating, segments=$asSegments"
                        val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                        val limit = allowance(pool)
                        val held = ArrayList<PlatformBuffer>()
                        repeat(ALTERNATIONS) { i ->
                            val size = if (i % 2 == 0) 1 else large
                            val piece = BufferFactory.Default.allocate(size.bytes)
                            piece.writeBytes(ByteArray(size) { i.toByte() }, 0, size)
                            piece.resetForRead()
                            held += piece
                            if (asSegments) processor.append(byteSegmentsOfChunk(piece)) else processor.append(piece)
                            assertBounded(processor, limit, "$where at $i")
                        }
                        assertEquals(ALTERNATIONS / 2 * (1 + large), processor.available(), where)
                        processor.release()
                    }
                }
            }
        }

    /** What is written to [piece] is read from [got], whether that is the piece itself or a slice that holds it. */
    private fun assertSameMemory(
        piece: ReadWriteBuffer,
        got: ReadBuffer,
        message: String,
    ) {
        assertEquals(piece.capacity, got.remaining(), message)
        piece[0] = 0x5A.toByte()
        assertEquals(0x5A, got[got.position()], message)
        got.freeIfNeeded()
    }

    @Test
    fun aPieceTooSmallForItsObjectIsCopiedAndTheSmallestWorthHoldingIsHeld() =
        runTest {
            for ((name, pool) in pools()) {
                val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                processor.append(exact(1, 1))
                val below = exact(MIN_HELD - 1, 2)
                processor.append(below)
                val at = exact(MIN_HELD, 3)
                processor.append(at)
                processor.skip(1)
                val copied = processor.readBuffer(MIN_HELD - 1)
                assertTrue(copied !== below, "$name: $MIN_HELD_MINUS_ONE bytes are copied")
                assertSameMemory(at, processor.readBuffer(MIN_HELD), "$name: $MIN_HELD bytes are held as they are")
                processor.release()
            }
        }

    @Test
    fun anExactPieceIsHeldAsItIsAtEverySizeFromTheSmallestWorthHolding() =
        runTest {
            for ((name, pool) in pools()) {
                for (size in listOf(MIN_HELD, 100, 512, 1200, 1400, 4096, 4097, 9000)) {
                    val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                    processor.append(exact(1, 1))
                    val piece = exact(size, 2)
                    processor.append(piece)
                    processor.skip(1)
                    assertSameMemory(piece, processor.readBuffer(size), "$name: $size exact bytes are not copied")
                    processor.release()
                }
            }
        }

    @Test
    fun aPieceInALargerRunIsHeldOnlyWhenItPinsAtMostFourTimesItsBytes() =
        runTest {
            for ((name, pool) in pools()) {
                val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                processor.append(exact(1, 1))
                // a 64 KiB run and 64 bytes for the object: 16400 bytes is the least that pins at most 4 x its bytes
                val inRun = { size: Int ->
                    (pool.acquire(PIECE_CAPACITY.bytes) as PlatformBuffer).also { b ->
                        b.writeBytes(ByteArray(size) { 2 }, 0, size)
                        b.resetForRead()
                    }
                }
                val justEnough = inRun(ENOUGH_IN_RUN)
                processor.append(justEnough)
                val justShort = inRun(ENOUGH_IN_RUN - 1)
                processor.append(justShort)
                val wasteful = inRun(4097)
                processor.append(wasteful)
                processor.skip(1)
                assertSame(justEnough, processor.readBuffer(ENOUGH_IN_RUN), "$name: 16400 bytes in 64 KiB are held")
                free(justEnough)
                val copied = processor.readBuffer(ENOUGH_IN_RUN - 1)
                assertTrue(copied !== justShort, "$name: 16399 bytes in 64 KiB are copied")
                free(copied)
                val copiedToo = processor.readBuffer(4097)
                assertTrue(copiedToo !== wasteful, "$name: 4097 bytes in 64 KiB are copied")
                free(copiedToo)
                processor.release()
            }
        }

    @Test
    fun segmentsPinningALargeRunAreCopiedButSlicesThatShareItAreHeld() =
        runTest {
            val pool = BufferPool.io
            val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
            processor.append(exact(1, 1))
            var released = 0
            val run = BufferFactory.managed().allocate(PIECE_CAPACITY.bytes)
            run.writeBytes(ByteArray(PIECE_CAPACITY) { it.toByte() }, 0, PIECE_CAPACITY)
            run.resetForRead()
            val source = foreignByteSegments(listOf(run)) { released++ }
            val slices = PIECE_CAPACITY / SLICE
            // One slice of a run only two handles share pins half the run for SLICE bytes: copied.
            val first = sliceOf(source, 0)
            processor.append(first)
            assertEquals(0, released, "the source still holds the run")
            assertTrue(processor.heldCapacity() <= 2 * SLICE + MIN_BLOCK + 1, "a lone slice of a 64 KiB run is copied, not held")
            // Every slice of the run alive at once: together they justify the run, so they are all held.
            val rest = (1 until slices).map { sliceOf(source, it) }
            rest.forEach { processor.append(it) }
            source.close()
            assertEquals(0, released, "the held slices keep the run")
            assertEquals(1 + slices * SLICE, processor.available())
            processor.skip(1 + SLICE)
            val back = processor.readBuffer(SLICE)
            assertEquals(SLICE.toByte(), back.readByte())
            free(back)
            processor.release()
            assertEquals(1, released, "the run is released once, after the last slice")
        }

    private fun sliceOf(
        source: ByteSegments,
        index: Int,
    ): ByteSegments {
        val target = segmentsBegin()
        segmentsAppendShared(target, handleOf(source), 0, index * SLICE, SLICE)
        return byteSegmentsOf(target)
    }

    private fun exact(
        size: Int,
        value: Byte,
    ): PlatformBuffer {
        val buffer = BufferFactory.Default.allocate(size.bytes)
        buffer.writeBytes(ByteArray(size) { value }, 0, size)
        buffer.resetForRead()
        return buffer
    }

    @Test
    fun theSameFramesParseAtEverySplit() =
        runTest {
            for ((name, pool) in pools()) {
                for (size in splits) {
                    for (asSegments in listOf(true, false)) {
                        val processor = StreamProcessor.create(pool) as DefaultStreamProcessor
                        val source = PieceSource(pool, dataFor(size), size, asSegments)
                        val kept = ArrayList<ReadBuffer>()
                        while (!source.done) {
                            source.feed(processor)
                            parse(processor, kept, source.pooled)
                        }
                        assertEquals(0, processor.available(), "$name split $size segments=$asSegments")
                        processor.release()
                        finishChecks(kept, source)
                    }
                }
            }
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
        const val MIN_HELD = 22
        const val MIN_HELD_MINUS_ONE = MIN_HELD - 1
        const val LARGE = 5000
        const val ENOUGH_IN_RUN = (PIECE_CAPACITY + 64) / 4
        const val CYCLES = 8
        const val TINY_PIECE = 64
        const val READ_EVERY = 2048

        /** Each step counts all that is held, so the work grows with the square: enough steps for a block wasted per step to break the bound. */
        const val ALTERNATIONS = 200
        const val SLICE = 1024
    }
}
