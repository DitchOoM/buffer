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
import com.ditchoom.buffer.pool.segmentsRunWindow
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
        val run: (PlatformBuffer) -> Unit,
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
            Operation("slice()") { it.slice() },
            Operation("slice(offset, length)") { it.slice(0, 4) },
            Operation("hashCode") { it.hashCode() },
            Operation("equals") { it == other() },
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
            Operation("set(byte)") { it[0] = 1.toByte() },
            Operation("set(short)") { it[0] = 1.toShort() },
            Operation("set(int)") { it[0] = 1 },
            Operation("set(long)") { it[0] = 1L },
            Operation("set(float)") { it[0] = 1f },
            Operation("set(double)") { it[0] = 1.0 },
            Operation("set(range)") { it.set(0, zeros(), 0, 8) },
            Operation("writeByte") { it.writeByte(1) },
            Operation("writeShort") { it.writeShort(1) },
            Operation("writeInt") { it.writeInt(1) },
            Operation("writeLong") { it.writeLong(1) },
            Operation("writeFloat") { it.writeFloat(1f) },
            Operation("writeDouble") { it.writeDouble(1.0) },
            Operation("writeBytes") { it.writeBytes(ByteArray(8), 0, 8) },
            Operation("writeText") { it.writeText("text") },
            Operation("write(buffer)") { it.write(zeros()) },
            Operation("write(range)") { it.write(zeros(), 0, 8) },
            Operation("fill") { it.fill(1) },
            Operation("fill(index, length)") { it.fill(0, 8, 1) },
            Operation("moveWithin") { it.moveWithin(MARK, 0, 4) },
            Operation("compact") {
                it.compact()
            },
            Operation("xorMask") { it.xorMask(0x01020304) },
            Operation("xorMaskCopy") { it.xorMaskCopy(zeros(), 0x01020304) },
            Operation("resetForWrite") { it.resetForWrite() },
            Operation("resetForRead") { it.resetForRead() },
            Operation("position(n)") { it.position(1) },
            Operation("setLimit") { it.setLimit(1) },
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
    ) {
        val wentThrough = ArrayList<String>()
        for (operation in reads + writes) {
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

    private fun onEachPool(test: (String, BufferPool) -> PlatformBuffer) {
        for ((name, pool) in pools()) {
            val stale = test(name, pool)
            val next = pool.acquire(SIZE.bytes) as PlatformBuffer
            assertRefused(name, stale, next)
            pool.release(next)
        }
    }

    private fun BufferPool.take() = (acquire(SIZE.bytes) as PlatformBuffer).also { it.resetForWrite() }

    @Test
    fun aHandleAfterRelease() = onEachPool { _, pool -> pool.take().also { pool.release(it) } }

    @Test
    fun aHandleAfterItsOwnFree() = onEachPool { _, pool -> pool.take().also { it.freeNativeMemory() } }

    @Test
    fun aSliceAfterItsChunkWasReleased() =
        onEachPool { _, pool ->
            val chunk = pool.take()
            chunk.slice().also { pool.release(chunk) }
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

    /** The memory a closed value held, in the hands of the next one to take it: a raw buffer, which only its new owner checks. */
    private fun onEachValue(use: (ByteSegments) -> ReadBuffer) {
        for ((name, pool) in pools()) {
            val stale = use(pool.sealed()) as PlatformBuffer
            val next = pool.sealed()
            val problems = ArrayList<String>()
            for (operation in reads + writes) {
                try {
                    operation.run(stale)
                    problems += operation.name
                } catch (_: IllegalStateException) {
                    // refused
                }
            }
            var sum = 0
            next.forEachRun { run -> while (run.hasRemaining()) sum += run.readByte() }
            assertEquals(SIZE * 0x11, sum, "$name: the next value's bytes")
            next.close()
            assertEquals(emptyList(), problems, name)
        }
    }

    @Test
    fun aRunKeptPastTheClose() =
        onEachValue { segments ->
            var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
            segments.forEachRun { kept = it }
            segments.close()
            kept
        }

    @Test
    fun aRunWindowKeptPastTheClose() =
        onEachValue { segments ->
            segmentsRunWindow(handleOf(segments), run = 0, consumed = 8).also { segments.close() }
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

    /** A run that two values hold is lent as a view of its own, whoever the memory belongs to: refused after the last close. */
    @Test
    fun aSharedRunOfForeignMemoryKeptPastTheLastClose() {
        val memory = other()
        var given = 0
        val segments = byteSegmentsOfRun(memory, RunRelease { given++ })
        val second = segments.share()
        var run: ReadBuffer = ReadBuffer.EMPTY_BUFFER
        segments.forEachRun { run = it }
        val slice = run.slice()
        assertEquals(FILL, slice[0])
        segments.close()
        second.close()
        assertEquals(1, given)
        for (stale in listOf(run, slice)) {
            for (operation in reads) {
                assertFailsWith<IllegalStateException>(operation.name) { operation.run(stale as PlatformBuffer) }
            }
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

    /** Compared by content only with another buffer: a debugger or a collection may ask an ended handle about anything. */
    @Test
    fun aHandleThatEndedIsItselfAndNoOtherKindOfObject() {
        val pool =
            BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 1, defaultBufferSize = SIZE.bytes, factory = BufferFactory.managed())
        val handle = pool.acquire(SIZE.bytes)
        pool.release(handle)
        assertTrue(handle.equals(handle))
        assertFalse(handle.equals("no buffer"))
        assertFailsWith<IllegalStateException> { handle.equals(other()) }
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
            (reads + writes).filter { it.name != "equals" && it.name != "hashCode" }.mapNotNull { operation ->
                // a raw run is itself, not its bytes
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
