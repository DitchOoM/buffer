@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.pool.withBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * [BufferPool.release] and [withBuffer] take the memory back at once, whoever still holds a slice of it: every handle on it is
 * refused from then on, and the memory goes back exactly once.
 */
class UseAfterPoolReleaseTests {
    private fun onEachPool(test: (BufferPool, String) -> Unit) {
        for (mode in listOf(ThreadingMode.SingleThreaded, ThreadingMode.MultiThreaded)) {
            val pool = BufferPool(mode, maxPoolSize = 4, defaultBufferSize = 4096.bytes)
            test(pool, "$mode")
            pool.trim()
        }
        test(BufferPool.io, "io")
    }

    private fun ReadBuffer.free() = (this as PlatformBuffer).freeNativeMemory()

    private fun assertGoesBackOnce(
        pool: BufferPool,
        name: String,
    ) {
        val taken = List(3) { pool.acquire(4096.bytes) }
        taken.forEachIndexed { i, buffer -> buffer.writeByte(i.toByte()) }
        taken.forEachIndexed { i, buffer -> assertEquals(i.toByte(), buffer[0], "$name: two acquirers share one chunk") }
        taken.forEach { pool.release(it) }
    }

    @Test
    fun aHandleIsRefusedAfterRelease() =
        onEachPool { pool, name ->
            val buffer = pool.acquire(4096.bytes)
            pool.release(buffer)
            assertFailsWith<IllegalStateException>("$name: read") { buffer[0] }
            assertFailsWith<IllegalStateException>("$name: write") { buffer.writeByte(1) }
            assertFailsWith<IllegalStateException>("$name: slice") { buffer.slice() }
        }

    @Test
    fun aHandleIsRefusedAfterWithBuffer() =
        onEachPool { pool, name ->
            val escaped = pool.withBuffer(4096.bytes) { it }
            assertFailsWith<IllegalStateException>(name) { escaped[0] }
        }

    @Test
    fun aSliceIsRefusedAfterItsChunkWasReleased() =
        onEachPool { pool, name ->
            val buffer = pool.acquire(4096.bytes)
            val slice = buffer.slice()
            val sliceOfSlice = slice.slice()
            pool.release(buffer)
            assertFailsWith<IllegalStateException>("$name: slice") { slice[0] }
            assertFailsWith<IllegalStateException>("$name: slice of a slice") { sliceOfSlice[0] }
            // Giving a refused slice back is allowed and does nothing.
            slice.free()
            sliceOfSlice.free()
            assertGoesBackOnce(pool, name)
        }

    @Test
    fun releasingAgainDoesNothing() =
        onEachPool { pool, name ->
            val twice = pool.acquire(4096.bytes)
            pool.release(twice)
            pool.release(twice)
            twice.free()
            val freedFirst = pool.acquire(4096.bytes)
            freedFirst.free()
            pool.release(freedFirst)
            assertGoesBackOnce(pool, name)
        }

    @Test
    fun releasingAfterAFreeLeavesTheSlicesTheirMemory() =
        onEachPool { pool, name ->
            val buffer = pool.acquire(4096.bytes)
            buffer.writeByte(7)
            buffer.position(0)
            val slice = buffer.slice()
            buffer.free()
            pool.release(buffer)
            val other = pool.acquire(4096.bytes)
            other.writeByte(9)
            assertEquals(7, slice[0], "$name: the chunk went back while a slice held it")
            other.free()
            slice.free()
            assertGoesBackOnce(pool, name)
        }

    @Test
    fun releasingASliceDropsItsReference() =
        onEachPool { pool, name ->
            val buffer = pool.acquire(4096.bytes)
            val slice = buffer.slice() as PlatformBuffer
            pool.release(slice)
            assertFailsWith<IllegalStateException>("$name: the slice") { slice[0] }
            buffer.writeByte(3)
            assertEquals(3, buffer[0], "$name: the chunk is still held")
            buffer.free()
            assertGoesBackOnce(pool, name)
        }

    /** A slice kept with its own reference works until its own release, also when the handle was freed long before. */
    @Test
    fun aSliceOutlivesAFreeUntilItsOwnRelease() =
        onEachPool { pool, name ->
            val buffer = pool.acquire(4096.bytes)
            buffer.writeByte(5)
            buffer.position(0)
            val slice = buffer.slice()
            val nested = slice.slice()
            buffer.free()
            assertEquals(5, slice[0], name)
            slice.free()
            assertFailsWith<IllegalStateException>(name) { slice[0] }
            assertEquals(5, nested[0], "$name: a slice of the slice holds its own reference")
            nested.free()
            assertFailsWith<IllegalStateException>(name) { nested[0] }
            assertGoesBackOnce(pool, name)
        }

    /** The bytes a [ByteSegments] value and its shares hold go back with the last of them, and are readable until then. */
    @Test
    fun sharedSegmentsOutliveTheFirstClose() {
        val chunk = BufferPool.io.acquire(4096.bytes)
        chunk.writeInt(0x01020304)
        chunk.resetForRead()
        val first = byteSegmentsOfChunk(chunk)
        val second = first.share()
        first.close()
        var seen = 0
        second.forEachRun { seen = it.getInt(0) }
        assertEquals(0x01020304, seen)
        // A slice retained from a run has a reference of its own: it works after the last close, until it is freed.
        val retained = segmentsRunSlice(handleOf(second), run = 0, from = 0, length = 4)
        second.close()
        assertEquals(0x01020304, retained.getInt(0))
        retained.free()
        assertFailsWith<IllegalStateException> { chunk[0] }
        assertGoesBackOnce(BufferPool.io, "io")
    }
}
