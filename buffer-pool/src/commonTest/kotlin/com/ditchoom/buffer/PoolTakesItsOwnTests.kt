@file:OptIn(InternalBufferApi::class, RawPoolApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.RawReleaseException
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.forEachRunInPlace
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PoolTakesItsOwnTests {
    private fun pools() =
        listOf(
            "single-threaded" to BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 4, defaultBufferSize = 64.bytes),
            "multi-threaded" to BufferPool(ThreadingMode.MultiThreaded, maxPoolSize = 4, defaultBufferSize = 64.bytes),
            "io" to BufferPool.io,
        )

    /** A pool's own memory only: a view of lent memory would be handed out a second time beside its owner. */
    @Test
    fun noPoolTakesAViewBack() {
        for ((name, pool) in pools()) {
            val chain = ChainedWriteBuffer(pool)
            repeat(8) { chain.writeLong(0x1111111111111111L) }
            val value = (chain.seal() as ChainSeal.Fits).segments
            val handle = handleOf(value)
            var run: ReadBuffer = ReadBuffer.EMPTY_BUFFER
            value.forEachRun { run = it }
            val kept = segmentsRunSlice(handle, run = 0, from = 0, length = 16)
            for (view in listOf(run, run.slice(), kept, kept.slice())) {
                val before = pool.stats().currentPoolSize
                assertFailsWith<RawReleaseException.LentView>(name) { pool.release(view as PlatformBuffer) }
                assertFailsWith<RawReleaseException.LentView>(name) { pool.releaseRaw(view as PlatformBuffer) }
                assertEquals(before, pool.stats().currentPoolSize, name)
                assertEquals(0x11, view[0], "$name: a refused view is still what it was")
            }
            kept.freeIfNeeded()
            value.close()
        }
    }

    /** Another pool's buffer is refused by name, not taken for a view. */
    @Test
    fun anotherPoolsBufferIsRefused() {
        for ((name, pool) in pools()) {
            for ((from, other) in pools()) {
                if (from == name) continue
                val buffer = other.acquire(64.bytes)
                val refused = assertFailsWith<IllegalArgumentException>("$from to $name") { pool.release(buffer) }
                assertEquals("Cannot release a buffer to a different pool than the one it was acquired from", refused.message)
                buffer.writeByte(1)
                buffer.freeIfNeeded()
            }
        }
    }

    private class Stopped : RuntimeException()

    /** Lending a run takes no count on its chunk: once both values are closed the chunk is free, whatever the reader did. */
    @Test
    fun aSharedChunkGoesBackAfterItsRunsWereLent() {
        val readers =
            listOf<Pair<String, (ByteSegments) -> Unit>>(
                "read" to { it.forEachRun { run -> assertEquals(0x11, run[0]) } },
                "sliced" to { it.forEachRun { run -> assertEquals(0x11, run.slice(8, 8).slice()[0]) } },
                "in place" to { it.forEachRunInPlace { run -> assertEquals(0x11, run[0]) } },
                "thrown out of" to { assertFailsWith<Stopped> { it.forEachRun { throw Stopped() } } },
                "thrown out of in place" to { assertFailsWith<Stopped> { it.forEachRunInPlace { throw Stopped() } } },
            )
        val makers =
            listOf<Pair<String, (BufferPool) -> ByteSegments>>(
                "chain" to { pool ->
                    val chain = ChainedWriteBuffer(pool)
                    repeat(8) { chain.writeLong(0x1111111111111111L) }
                    (chain.seal() as ChainSeal.Fits).segments
                },
                "chunk" to { pool ->
                    val chunk = pool.acquire(64.bytes)
                    chunk.fill(0x11)
                    chunk.resetForRead()
                    byteSegmentsOfChunk(chunk)
                },
            )
        val problems = ArrayList<String>()
        for ((name, pool) in pools()) {
            for ((maker, make) in makers) {
                for ((reader, read) in readers) {
                    make(pool).close() // the pool holds the chunk before the count starts
                    val before = pool.stats()
                    repeat(ROUNDS) {
                        val first = make(pool)
                        val second = first.share()
                        read(first)
                        read(second)
                        first.close()
                        read(second)
                        second.close()
                    }
                    val after = pool.stats()
                    val what = "$name, $maker, $reader"
                    if (after.currentPoolSize != before.currentPoolSize) {
                        problems += "$what: ${before.currentPoolSize} free before, ${after.currentPoolSize} after"
                    }
                    if (after.poolMisses != before.poolMisses) {
                        problems += "$what: ${after.poolMisses - before.poolMisses} chunks made anew"
                    }
                }
            }
        }
        assertEquals(emptyList(), problems)
    }

    private companion object {
        const val ROUNDS = 8
    }
}
