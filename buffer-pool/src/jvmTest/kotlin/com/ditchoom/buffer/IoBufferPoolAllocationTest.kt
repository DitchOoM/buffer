package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.IoBufferPool
import com.ditchoom.buffer.pool.LockFreeBufferPool
import com.ditchoom.buffer.pool.PooledBuffer
import com.ditchoom.buffer.pool.RawPoolApi
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The io pool's steady state allocates nothing: a take of a warm run and its release are 0 B (the run is a view made once
 * at slab birth), and the handle path costs what [LockFreeBufferPool]'s costs, the [PooledBuffer] it returns and no more.
 *
 * Gates take the fewest bytes over 8 rounds: one round can be charged a JIT compile request's own allocation.
 * They hold with the raw-release checks on (`-ea`), which the tests run under, and under `-XX:TieredStopAtLevel=1`.
 */
@OptIn(RawPoolApi::class)
class IoBufferPoolAllocationTest {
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

    private fun rawCycles(
        pool: BufferPool,
        calls: Int,
    ): () -> Unit =
        {
            for (i in 0 until calls) {
                val run = pool.acquireRaw(64.bytes)
                sink[i and 15] = run
                pool.releaseRaw(run)
            }
        }

    private fun handleCycles(
        pool: BufferPool,
        calls: Int,
    ): () -> Unit =
        {
            for (i in 0 until calls) {
                val buffer = pool.acquire(64.bytes) as PooledBuffer
                sink[i and 15] = buffer
                buffer.freeNativeMemory()
            }
        }

    @Test
    fun aWarmRawTakeAndReleaseAllocateNothing() {
        val pool = IoBufferPool()
        val cycle = rawCycles(pool, 2_000)
        repeat(200) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "2,000 raw take/release cycles on the io pool allocated")
    }

    @Test
    fun theSharedPoolsWarmRawCycleAllocatesNothing() {
        val cycle = rawCycles(BufferPool.io, 2_000)
        repeat(200) { cycle() }
        assertEquals(0L, fewestBytesOver8Rounds(cycle), "2,000 raw take/release cycles on BufferPool.io allocated")
    }

    @Test
    fun aSpreadOfRunsHeldAndReturnedAllocatesNothing() {
        // Fan out across several slabs, then return: the stack moves between slabs, still without a view or a node made.
        val pool = IoBufferPool()
        val held = arrayOfNulls<PlatformBuffer>(64)
        val round = {
            for (i in held.indices) held[i] = pool.acquireRaw(ByteCount.ZERO)
            for (i in held.indices) pool.releaseRaw(held[i]!!)
        }
        repeat(200) { round() }
        assertEquals(0L, fewestBytesOver8Rounds(round), "64 runs out and back allocated")
    }

    @Test
    fun theHandlePathCostsWhatTheLockFreePoolsHandleCosts() {
        val io = IoBufferPool()
        val lockFree = LockFreeBufferPool(maxPoolSize = 64, defaultBufferSize = 64, factory = BufferFactory.managed())
        val ioCycle = handleCycles(io, 2_000)
        val lockFreeCycle = handleCycles(lockFree, 2_000)
        repeat(200) {
            ioCycle()
            lockFreeCycle()
        }
        assertEquals(
            fewestBytesOver8Rounds(lockFreeCycle),
            fewestBytesOver8Rounds(ioCycle),
            "the io pool's acquire/free allocates more than the PooledBuffer handle the lock-free pool allocates",
        )
    }
}
