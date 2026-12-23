@file:OptIn(InternalBufferApi::class, RawPoolApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.RunRelease
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.byteSegmentsOfRun
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * No operation reaches the memory of a pool through something that was given back: every member that touches bytes, and every
 * function built on them, is refused, and the bytes the next owner wrote stay as they are. One table of operations for every
 * kind of handle, so an operation is tested on all of them or on none.
 */
class StaleHandleTests {
    private class Operation(
        val name: String,
        val run: (ReadBuffer) -> Unit,
    )

    private fun writing(
        name: String,
        run: (PlatformBuffer) -> Unit,
    ) = Operation(name) { run(it as PlatformBuffer) }

    /** The cursor of a handle or a run is the memory's own, so it ends with them. */
    private val cursor =
        listOf(
            Operation("position()") { it.position() },
            Operation("limit()") { it.limit() },
            Operation("remaining()") { it.remaining() },
            Operation("hasRemaining()") { it.hasRemaining() },
        )

    private fun other() =
        BufferFactory
            .managed()
            .allocate(SIZE.bytes)
            .apply { fill(FILL) }
            .apply { resetForRead() }

    private val reads =
        listOf(
            Operation("get") { it[0] },
            Operation("getUnchecked") { it.getUnchecked(0) },
            Operation("getShort") { it.getShort(0) },
            Operation("getInt") { it.getInt(0) },
            Operation("getLong") { it.getLong(0) },
            Operation("getLongUnchecked") { it.getLongUnchecked(0) },
            Operation("getFloat") { it.getFloat(0) },
            Operation("getDouble") { it.getDouble(0) },
            Operation("readByte") { it.readByte() },
            Operation("readShort") { it.readShort() },
            Operation("readInt") { it.readInt() },
            Operation("readLong") { it.readLong() },
            Operation("readFloat") { it.readFloat() },
            Operation("readDouble") { it.readDouble() },
            Operation("readByteArray") { it.readByteArray(4) },
            Operation("readInto") { it.readInto(ByteArray(4), 0, 4) },
            Operation("readText") { it.readText(4) },
            Operation("readText(proof)") { it.readText((Utf8Checked.of(other(), 0, 8) as Utf8Check.Valid).proof) },
            Operation("slice()") { it.slice() },
            Operation("slice(offset, length)") { it.slice(0, 4) },
            Operation("hashRange") { it.hashRange(0, 8) },
            Operation("hash64") { it.hash64() },
            Operation("crc32") { it.crc32(0, 8) },
            Operation("regionEquals") { it.regionEquals(0, other(), 0, 8) },
            Operation("regionEquals as the other") { other().regionEquals(0, it, 0, 8) },
            Operation("contentEquals") { it.contentEquals(other()) },
            Operation("contentEquals as the other") { other().contentEquals(it) },
            Operation("mismatch") { it.mismatch(other()) },
            Operation("mismatch as the other") { other().mismatch(it) },
            Operation("indexOf(byte)") { it.indexOf(FILL) },
            Operation("indexOf(short)") { it.indexOf(1.toShort()) },
            Operation("indexOf(int)") { it.indexOf(1) },
            Operation("indexOf(long)") { it.indexOf(1L) },
            Operation("indexOf(short, aligned)") { it.indexOf(1.toShort(), aligned = true) },
            Operation("indexOf(int, aligned)") { it.indexOf(1, aligned = true) },
            Operation("indexOf(long, aligned)") { it.indexOf(1L, aligned = true) },
            Operation("Utf8Checked.of") { Utf8Checked.of(it, 0, 8) },
            Operation("readText, lenient") { it.readText(4, Utf8.Lenient) },
            Operation("encodeHexInto") { it.encodeHexInto(BufferFactory.managed().allocate(SIZE.bytes), 0, 8) },
            Operation("encodeBase64Into") { it.encodeBase64Into(BufferFactory.managed().allocate(SIZE.bytes), 0, 6) },
            Operation("toHexString") { it.toHexString(0, 8) },
            Operation("validateUtf8") { it.validateUtf8(0, 8) },
            Operation("write from it") { BufferFactory.managed().allocate(SIZE.bytes).write(it) },
            Operation("write a range from it") { BufferFactory.managed().allocate(SIZE.bytes).write(it, 0, 8) },
            Operation("set a range from it") { BufferFactory.managed().allocate(SIZE.bytes).set(0, it, 0, 8) },
            Operation("xorMaskCopy from it") { BufferFactory.managed().allocate(SIZE.bytes).xorMaskCopy(it, 0x01020304) },
            Operation("unwrapFully") { it.unwrapFully() },
            Operation("nativeMemoryAccess") { it.nativeMemoryAccess?.nativeAddress ?: it[0] },
            Operation("managedMemoryAccess") { it.managedMemoryAccess?.backingArray ?: it[0] },
        )

    private val writes =
        listOf(
            writing("set(byte)") { it[0] = 1.toByte() },
            writing("set(short)") { it[0] = 1.toShort() },
            writing("set(int)") { it[0] = 1 },
            writing("set(long)") { it[0] = 1L },
            writing("set(float)") { it[0] = 1f },
            writing("set(double)") { it[0] = 1.0 },
            writing("set(range)") { it.set(0, zeros(), 0, 8) },
            writing("writeByte") { it.writeByte(1) },
            writing("writeShort") { it.writeShort(1) },
            writing("writeInt") { it.writeInt(1) },
            writing("writeLong") { it.writeLong(1) },
            writing("writeFloat") { it.writeFloat(1f) },
            writing("writeDouble") { it.writeDouble(1.0) },
            writing("writeBytes") { it.writeBytes(ByteArray(8), 0, 8) },
            writing("writeText") { it.writeText("text") },
            writing("write(buffer)") { it.write(zeros()) },
            writing("write(range)") { it.write(zeros(), 0, 8) },
            writing("fill") { it.fill(1) },
            writing("fill(index, length)") { it.fill(0, 8, 1) },
            writing("moveWithin") { it.moveWithin(MARK, 0, 4) },
            writing("compact") {
                it.compact()
            },
            writing("xorMask") { it.xorMask(0x01020304) },
            writing("xorMask, no mask") { it.xorMask(0) },
            writing("xorMask, from an offset") { it.xorMask(0x01020304, 3) },
            writing("xorMaskCopy") { it.xorMaskCopy(zeros(), 0x01020304) },
            writing("resetForWrite") { it.resetForWrite() },
            writing("resetForRead") { it.resetForRead() },
            writing("position(n)") { it.position(1) },
            writing("setLimit") { it.setLimit(1) },
        )

    private fun zeros() =
        BufferFactory
            .managed()
            .allocate(8.bytes)
            .apply { fill(0) }
            .apply { resetForRead() }

    private fun pools(): List<Pair<String, BufferPool>> =
        listOf(
            "single" to BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 4, defaultBufferSize = SIZE.bytes),
            "single, managed" to
                BufferPool(
                    ThreadingMode.SingleThreaded,
                    maxPoolSize = 4,
                    defaultBufferSize = SIZE.bytes,
                    factory = BufferFactory.managed(),
                ),
            "multi" to BufferPool(ThreadingMode.MultiThreaded, maxPoolSize = 4, defaultBufferSize = SIZE.bytes),
            "io" to BufferPool.io,
        )

    /** Every operation on [stale] is refused, and the bytes of [next], the memory's owner now, stay as they are. */
    private fun assertRefused(
        what: String,
        stale: PlatformBuffer,
        next: PlatformBuffer,
        operations: List<Operation>,
    ) {
        val wentThrough = ArrayList<String>()
        for (operation in operations) {
            next.setLimit(next.capacity)
            next.position(0)
            for (i in 0 until SIZE) next[i] = FILL
            next[MARK] = MARKED
            try {
                operation.run(stale)
                wentThrough += operation.name
            } catch (_: IllegalStateException) {
                // refused
            }
            val changed = (0 until SIZE).filter { next[it] != if (it == MARK) MARKED else FILL }
            if (changed.isNotEmpty()) wentThrough += "${operation.name} changed the next owner's bytes at $changed"
            if (next.position() != 0 || next.limit() != next.capacity) wentThrough += "${operation.name} moved the next owner's position"
        }
        assertEquals(emptyList(), wentThrough, what)
    }

    private fun onEachPool(
        operations: List<Operation> = reads + writes,
        test: (String, BufferPool) -> PlatformBuffer,
    ) {
        for ((name, pool) in pools()) {
            val stale = test(name, pool)
            val next = pool.acquire(SIZE.bytes) as PlatformBuffer
            assertRefused(name, stale, next, operations)
            pool.release(next)
        }
    }

    private fun BufferPool.take() = (acquire(SIZE.bytes) as PlatformBuffer).also { it.resetForWrite() }

    @Test
    fun aHandleAfterRelease() = onEachPool(reads + writes + cursor) { _, pool -> pool.take().also { pool.release(it) } }

    @Test
    fun aHandleAfterItsOwnFree() = onEachPool(reads + writes + cursor) { _, pool -> pool.take().also { it.freeNativeMemory() } }

    @Test
    fun aSliceAfterItsChunkWasReleased() =
        onEachPool { _, pool ->
            val chunk = pool.take()
            chunk.slice().also { pool.release(chunk) }
        }

    /** A search for a value that has more bytes than the slice reads nothing, and is refused all the same. */
    @Test
    fun aSliceShorterThanWhatIsSearched() {
        val searches = reads.filter { it.name.startsWith("indexOf(") }
        onEachPool(searches) { _, pool ->
            val chunk = pool.take()
            chunk.slice(0, 1).also { pool.release(chunk) }
        }
    }

    @Test
    fun aRangeSliceOfASliceAfterItsChunkWasReleased() =
        onEachPool { _, pool ->
            val chunk = pool.take()
            chunk.slice().slice(0, SIZE).also { pool.release(chunk) }
        }

    @Test
    fun aSliceAfterItsOwnFree() =
        onEachPool { _, pool ->
            val chunk = pool.take()
            val slice = chunk.slice()
            slice.freeNativeMemory()
            chunk.freeNativeMemory()
            slice
        }

    private fun BufferPool.sealed(): ByteSegments {
        val chain = ChainedWriteBuffer(this)
        repeat(SIZE / Long.SIZE_BYTES) { chain.writeLong(0x1111111111111111L) }
        return (chain.seal() as ChainSeal.Fits).segments
    }

    private fun wentThrough(
        stale: ReadBuffer,
        operations: List<Operation>,
        moment: String,
    ): List<String> =
        operations.mapNotNull { operation ->
            try {
                operation.run(stale)
                "${operation.name}, $moment"
            } catch (_: IllegalStateException) {
                null
            }
        }

    /**
     * The memory a closed value held, in the hands of the next one to take it: what was kept of the first is refused before the next
     * one's run is lent, while it is, and after.
     */
    private fun onEachValue(
        operations: List<Operation> = reads + writes,
        use: (ByteSegments) -> ReadBuffer,
    ) {
        for ((name, pool) in pools()) {
            val stale = use(pool.sealed())
            val next = pool.sealed()
            val problems = ArrayList<String>()
            problems += wentThrough(stale, operations, "before the next lend")
            next.forEachRun { problems += wentThrough(stale, operations, "during the next lend") }
            problems += wentThrough(stale, operations, "after the next lend")
            var sum = 0
            next.forEachRun { run -> while (run.hasRemaining()) sum += run.readByte() }
            assertEquals(SIZE * 0x11, sum, "$name: the next value's bytes")
            next.close()
            assertEquals(emptyList(), problems, name)
        }
    }

    @Test
    fun aRunKeptPastTheClose() =
        onEachValue(reads + writes + cursor) { segments ->
            var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
            segments.forEachRun { kept = it }
            segments.close()
            kept
        }

    @Test
    fun aSliceOfARunKeptPastTheClose() =
        onEachValue { segments ->
            var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
            segments.forEachRun { kept = it.slice() }
            segments.close()
            kept
        }

    @Test
    fun aRunLentWhileSharedKeptPastTheLastClose() =
        onEachValue { segments ->
            val second = segments.share()
            var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
            segments.forEachRun { kept = it }
            segments.close()
            second.close()
            kept
        }

    @Test
    fun aRetainedSliceAfterItsOwnFree() =
        onEachValue { segments ->
            val retained = segmentsRunSlice(handleOf(segments), run = 0, from = 0, length = SIZE)
            segments.close()
            assertEquals(0x11, retained[0], "a retained slice outlives the close")
            retained.freeIfNeeded()
            retained
        }

    @Test
    fun aSliceOfARetainedSliceAfterItsFree() =
        onEachValue { segments ->
            val retained = segmentsRunSlice(handleOf(segments), run = 0, from = 0, length = SIZE)
            val nested = retained.slice()
            segments.close()
            assertEquals(0x11, nested[0], "a slice of a retained slice is valid as long as that is")
            retained.freeIfNeeded()
            nested
        }

    /** A slice of a run stays refused when the run's memory is lent again, by the same slot and link. */
    @Test
    fun aSliceOfARunIsNotRevivedByTheNextValue() {
        for ((name, pool) in pools()) {
            val first = pool.sealed()
            var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
            first.forEachRun { kept = it.slice() }
            first.close()
            val second = pool.sealed()
            second.forEachRun { assertFailsWith<IllegalStateException>(name) { kept[0] } }
            second.close()
        }
    }

    /** What a buffer that is read-only looks like, as an Apple NW chunk is: no [PlatformBuffer], and neither are its slices. */
    private class ReadOnly(
        private val inner: ReadBuffer,
    ) : ReadBuffer by inner {
        override fun slice(byteOrder: ByteOrder): ReadBuffer = ReadOnly(inner.slice(byteOrder))

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): ReadBuffer = ReadOnly(inner.slice(offset, length, byteOrder))
    }

    /** Memory that is no pool's: its run and a slice of the run are refused after the last close, held by one value or two, written to or not. */
    @Test
    fun aRunOfForeignMemoryKeptPastTheLastClose() {
        val problems = ArrayList<String>()
        for (readOnly in listOf(false, true)) {
            for (shared in listOf(false, true)) {
                for (chunk in listOf(false, true)) {
                    val memory = if (readOnly) ReadOnly(other()) else other()
                    val segments = if (chunk) byteSegmentsOfChunk(memory) else byteSegmentsOfRun(memory, RunRelease {})
                    val second = if (shared) segments.share() else null
                    var run: ReadBuffer = ReadBuffer.EMPTY_BUFFER
                    segments.forEachRun { run = it }
                    val slice = run.slice()
                    val range = run.slice(8, 16)
                    val nested = slice.slice()
                    for (lent in listOf(run, slice, range, nested)) assertEquals(FILL, lent[0])
                    segments.close()
                    second?.close()
                    val what = "read-only $readOnly, shared $shared, chunk $chunk"
                    // A buffer with no memory of its own to name answers null for the two accesses, live or not.
                    problems += wentThrough(run, reads + cursor, "run, $what")
                    problems += wentThrough(slice, reads, "slice, $what")
                    problems += wentThrough(range, reads, "range, $what")
                    problems += wentThrough(nested, reads, "nested, $what")
                    if (!readOnly) problems += wentThrough(run, writes, "run, $what")
                }
            }
        }
        assertEquals(emptyList(), problems)
    }

    /** An object that is lent twice cannot tell its lends apart. */
    @Test
    fun everyLendIsAnObjectOfItsOwn() {
        for ((name, pool) in pools()) {
            val seen = ArrayList<ReadBuffer>()
            repeat(3) {
                val value = pool.sealed()
                repeat(2) { value.forEachRun { run -> seen += run } }
                value.close()
            }
            for (i in seen.indices) for (j in 0 until i) assertTrue(seen[i] !== seen[j], name)
        }
    }

    /** The release lands between the check that allows a slice and the slice itself: the one moment at which both have half happened. */
    @Test
    fun aSliceCutWhileItsChunkIsReleasedIsRefused() {
        val cuts =
            listOf<(PlatformBuffer) -> PlatformBuffer>(
                { it.slice() },
                { it.slice(0, 4) },
            )
        for (ofASlice in listOf(false, true)) {
            for (cut in cuts) {
                val memory = ActsWhileCut()
                val factory =
                    object : BufferFactory by BufferFactory.managed() {
                        override fun allocate(
                            size: ByteCount,
                            byteOrder: ByteOrder,
                        ): PlatformBuffer = memory
                    }
                val pool = BufferPool(ThreadingMode.MultiThreaded, maxPoolSize = 1, defaultBufferSize = SIZE.bytes, factory = factory)
                val chunk = pool.acquire(SIZE.bytes) as PlatformBuffer
                val from = if (ofASlice) chunk.slice() else chunk
                memory.whileCut = { pool.release(chunk) }
                val slice = cut(from)
                assertFailsWith<IllegalStateException>("of a slice: $ofASlice") { slice[0] }
            }
        }
    }

    /** Memory that does something while a slice of it is made; so do its slices. */
    private class ActsWhileCut(
        private val inner: PlatformBuffer = BufferFactory.managed().allocate(SIZE.bytes),
        private val first: ActsWhileCut? = null,
    ) : PlatformBuffer by inner {
        var whileCut: () -> Unit = {}

        private fun cut(make: () -> PlatformBuffer): PlatformBuffer {
            (first ?: this).whileCut()
            return ActsWhileCut(make(), first ?: this)
        }

        override fun slice(byteOrder: ByteOrder): PlatformBuffer = cut { inner.slice(byteOrder) }

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): PlatformBuffer = cut { inner.slice(offset, length, byteOrder) }
    }

    /** A debugger, a log line or a map may ask an ended handle about anything: it answers, for itself alone. */
    @Test
    fun aHandleThatEndedIsItselfAndNothingElse() {
        for ((name, pool) in pools()) {
            val handle = pool.acquire(SIZE.bytes)
            val alive = pool.acquire(SIZE.bytes)
            pool.release(handle)
            assertTrue(handle.equals(handle), name)
            assertFalse(handle.equals("no buffer"), name)
            assertFalse(handle.equals(other()), name)
            assertFalse(alive.equals(handle), name)
            assertEquals(handle.hashCode(), handle.hashCode(), name)
            pool.release(alive)
        }
    }

    /** Lending a run of a pooled chunk, and cutting it, takes no reference: the chunk is back in the pool with the last close. */
    @Test
    fun lendingAPooledChunkKeepsNoReference() {
        for (shared in listOf(false, true)) {
            val pool = BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 4, defaultBufferSize = SIZE.bytes)
            val chunk = pool.take()
            chunk.fill(FILL)
            chunk.resetForRead()
            val segments = byteSegmentsOfChunk(chunk)
            val second = if (shared) segments.share() else null
            segments.forEachRun { assertEquals(FILL, it[0]) }
            segments.close()
            second?.close()
            assertEquals(1, pool.stats().currentPoolSize, "shared $shared")
        }
    }

    /** A raw run of the io pool carries no handle; while nobody has it, it is refused too. */
    @Test
    fun aRawIoRunWhileItIsInThePool() {
        val raw = BufferPool.io.acquireRaw(SIZE.bytes)
        BufferPool.io.releaseRaw(raw)
        val wentThrough =
            (reads + writes).mapNotNull { operation ->
                try {
                    operation.run(raw)
                    operation.name
                } catch (_: IllegalStateException) {
                    null
                }
            }
        assertEquals(emptyList(), wentThrough)
    }

    private companion object {
        const val SIZE = 4096
        const val MARKED: Byte = 0x66
        const val MARK = 100
        const val FILL: Byte = 0x55
    }
}
