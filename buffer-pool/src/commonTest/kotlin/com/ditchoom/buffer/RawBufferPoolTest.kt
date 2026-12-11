package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.PooledBuffer
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.RawReleaseException
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.rawPoolChecks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * The raw pool path: a raw buffer comes back to the next raw or handle acquire, and a broken
 * contract fails loudly where the checks run (JVM tests with `-ea`, Kotlin/Native debug test binaries).
 */
@OptIn(RawPoolApi::class)
class RawBufferPoolTest {
    private fun pools() =
        ThreadingMode.entries.map {
            BufferPool(
                threadingMode = it,
                maxPoolSize = 4,
                defaultBufferSize = 64.bytes,
                factory = BufferFactory.managed(),
            )
        }

    /** On JS/Wasm the checks are off by design; the misuse tests say so instead of passing silently. */
    private fun checksRun(): Boolean {
        if (!rawPoolChecks) println("SKIPPED: raw-release checks are off on this platform (JS/Wasm or a release binary)")
        return rawPoolChecks
    }

    @Test
    fun aRawReleaseIsReusedByTheNextRawAndHandleAcquire() {
        for (pool in pools()) {
            val raw = pool.acquireRaw(64.bytes)
            raw.writeInt(7)
            pool.releaseRaw(raw)
            val again = pool.acquireRaw(64.bytes)
            assertSame(raw, again, "${pool.threadingMode}: the raw buffer is cached and handed back")
            assertEquals(0, again.position(), "${pool.threadingMode}: handed back write-ready")
            pool.releaseRaw(again)
            val handle = pool.acquire(64.bytes) as PooledBuffer
            assertSame(raw, handle.inner, "${pool.threadingMode}: the handle path shares the cache")
            handle.freeNativeMemory()
            assertEquals(1, pool.stats().currentPoolSize)
        }
    }

    @Test
    fun aHandleGivenToReleaseRawFailsEverywhere() {
        for (pool in pools()) {
            val handle = pool.acquire(64.bytes) as PlatformBuffer
            assertFailsWith<RawReleaseException.PooledHandle> { pool.releaseRaw(handle) }
            handle.freeNativeMemory()
            assertEquals(1, pool.stats().currentPoolSize, "${pool.threadingMode}: the refused release cached nothing")
        }
    }

    @Test
    fun aDoubleRawReleaseIsCaught() {
        if (!checksRun()) return
        for (pool in pools()) {
            val raw = pool.acquireRaw(64.bytes)
            pool.releaseRaw(raw)
            assertFailsWith<RawReleaseException.AlreadyCached> { pool.releaseRaw(raw) }
            assertEquals(1, pool.stats().currentPoolSize, "${pool.threadingMode}: cached once, not twice")
        }
    }

    @Test
    fun aDoubleRawReleaseAfterAnotherHolderTookTheBufferIsCaught() {
        if (!checksRun()) return
        for (pool in pools()) {
            val raw = pool.acquireRaw(64.bytes)
            pool.releaseRaw(raw)
            val handle = pool.acquire(64.bytes) as PooledBuffer
            assertSame(raw, handle.inner)
            assertFailsWith<RawReleaseException.MoreReleasesThanAcquires> { pool.releaseRaw(raw) }
            assertEquals(0, pool.stats().currentPoolSize, "${pool.threadingMode}: the holder's buffer was not cached")
            handle.freeNativeMemory()
        }
    }

    @Test
    fun aRawReleaseToAnotherPoolIsCaught() {
        if (!checksRun()) return
        val (owner, other) = pools()
        val raw = owner.acquireRaw(64.bytes)
        assertFailsWith<RawReleaseException.MoreReleasesThanAcquires> { other.releaseRaw(raw) }
        assertEquals(0, other.stats().currentPoolSize, "the foreign buffer was not cached")
        owner.releaseRaw(raw)
        assertEquals(1, owner.stats().currentPoolSize)
    }
}
