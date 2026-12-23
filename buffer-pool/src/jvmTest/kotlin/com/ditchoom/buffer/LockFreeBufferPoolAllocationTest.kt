package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.LockFreeBufferPool
import com.ditchoom.buffer.pool.PoolLender
import com.ditchoom.buffer.pool.PooledBuffer
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.rawPoolChecks
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A multi-threaded pool caches a released buffer without allocating, and hands a cached one back
 * allocating only the [PooledBuffer] handle the caller holds.
 *
 * Socket's CI caught `release` allocating a 24 B stack node per buffer while the pool was under its
 * cap (`LockFreeBufferPool.push < release < PooledBuffer.releaseRef < freeNativeMemory`).
 *
 * Gates take the fewest bytes over 8 rounds: one round can be charged a JIT compile request's own
 * allocation. `-XX:TieredStopAtLevel=1` runs must hold too, so nothing here relies on C2 escape
 * analysis removing an allocation.
 */
@OptIn(RawPoolApi::class)
class LockFreeBufferPoolAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private val sink = arrayOfNulls<Any>(16)

    private fun allocatedBytes(): Long = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)

    private fun fewestBytesOver8Rounds(block: () -> Unit): Long {
        var best = Long.MAX_VALUE
        repeat(8) {
            val before = allocatedBytes()
            block()
            best = minOf(best, allocatedBytes() - before)
        }
        return best
    }

    @Test
    fun releasingUpToTheCapAllocatesNothing() {
        val cap = 256
        val pool = LockFreeBufferPool(maxPoolSize = cap, defaultBufferSize = 64, factory = BufferFactory.managed())
        val held = arrayOfNulls<PlatformBuffer>(cap)
        // Takes the cap's worth of raw buffers out of the pool, leaving it empty.
        val drain = {
            for (i in 0 until cap) held[i] = (pool.acquire(64.bytes) as PooledBuffer).inner
        }
        val releaseAll = {
            for (i in 0 until cap) pool.release(held[i]!!)
        }
        repeat(200) {
            drain()
            releaseAll()
        }
        var bytes = Long.MAX_VALUE
        repeat(8) {
            drain()
            val before = allocatedBytes()
            releaseAll()
            bytes = minOf(bytes, allocatedBytes() - before)
        }
        assertEquals(cap, pool.stats().currentPoolSize, "every release under the cap is cached")
        assertEquals(0L, bytes, "releasing $cap buffers into an empty pool allocated $bytes B")
    }

    @Test
    fun anAcquireReleaseCycleAllocatesOnlyTheHandle() {
        val pool = LockFreeBufferPool(maxPoolSize = 64, defaultBufferSize = 64, factory = BufferFactory.managed())
        val calls = 2_000
        val cycle = {
            for (i in 0 until calls) {
                val buffer = pool.acquire(64.bytes) as PooledBuffer
                sink[i and 15] = buffer
                buffer.freeNativeMemory()
            }
        }
        repeat(20) { cycle() }
        val lender = PoolLender(pool)
        val raw = BufferFactory.managed().allocate(64.bytes)
        val handle = {
            for (i in 0 until calls) sink[i and 15] = PooledBuffer(raw, lender, i)
        }
        repeat(20) { handle() }
        val yardstick = fewestBytesOver8Rounds(handle) / calls
        // A header of 12 B and five fields of 4 B. One field more is 8 B more for everybody who takes a buffer from a pool.
        assertEquals(32L, yardstick, "one handle")
        val actual = fewestBytesOver8Rounds(cycle) / calls
        assertTrue(
            actual <= yardstick,
            "an acquire/release cycle allocated $actual B vs $yardstick B for the PooledBuffer handle alone",
        )
    }

    @Test
    fun aRawAcquireReleaseCycleAllocatesNothingMultiThreaded() = rawCycleAllocatesNothing(ThreadingMode.MultiThreaded)

    @Test
    fun aRawAcquireReleaseCycleAllocatesNothingSingleThreaded() = rawCycleAllocatesNothing(ThreadingMode.SingleThreaded)

    /**
     * The raw path with its misuse checks on (`-ea`), with several buffers cached in the size class
     * so the double-release walk has slots to visit: 0 B per cycle, no handle.
     */
    private fun rawCycleAllocatesNothing(mode: ThreadingMode) {
        check(rawPoolChecks) { "run with -ea: the gate must cover the checked raw path" }
        val pool = BufferPool(threadingMode = mode, maxPoolSize = 64, defaultBufferSize = 64.bytes, factory = BufferFactory.managed())
        val warm = Array(8) { pool.acquireRaw(64.bytes) }
        warm.forEach { pool.releaseRaw(it) }
        val calls = 2_000
        val cycle = {
            for (i in 0 until calls) {
                val buffer = pool.acquireRaw(64.bytes)
                sink[i and 15] = buffer
                pool.releaseRaw(buffer)
            }
        }
        repeat(20) { cycle() }
        val bytes = fewestBytesOver8Rounds(cycle)
        assertEquals(0L, bytes, "$calls raw $mode acquire/release cycles allocated $bytes B")
        assertEquals(8, pool.stats().currentPoolSize, "every raw release is cached")
    }
}
