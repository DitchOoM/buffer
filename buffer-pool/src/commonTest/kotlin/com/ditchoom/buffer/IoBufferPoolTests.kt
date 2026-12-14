package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.IoBufferPool
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.Slab
import com.ditchoom.buffer.pool.SlabHook
import com.ditchoom.buffer.pool.SlabHookApi
import com.ditchoom.buffer.pool.SlabRetired
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.attach
import com.ditchoom.buffer.pool.isPooledIoRun
import com.ditchoom.buffer.pool.withBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

private const val LARGE: Int = 128 * 1024

@OptIn(RawPoolApi::class, SlabHookApi::class)
class IoBufferPoolTests {
    /** Small runs (4 KiB), 4 to a slab, 8 idle at most: the same logic as the 64 KiB / 16 / 256 of BufferPool.io. */
    private fun smallPool() = IoBufferPool(runSize = 4096, runsPerSlab = 4, idleCapRuns = 8)

    @Test
    fun theSharedPoolIsMultiThreadedNativeAndOneValue() {
        val io = BufferPool.io
        assertEquals(ThreadingMode.MultiThreaded, io.threadingMode)
        assertTrue(io.allocatesNativeMemory)
        assertTrue(io === BufferPool.io)
        io.withBuffer(100.bytes) { buffer ->
            assertTrue(buffer.capacity >= 2048, "never answers less than 2 KiB, got ${buffer.capacity}")
            assertEquals(4096, buffer.capacity, "the 2 KiB floor lands a small request in the 4 KiB class")
        }
    }

    @Test
    fun aSmallRequestGetsASmallClassAndNotAWholeRun() {
        val pool = IoBufferPool()
        val held = List(5) { pool.acquire(2048.bytes) }
        assertEquals(List(5) { 4096 }, held.map { it.capacity }, "five 2 KiB buffers are 20 KiB, not 320 KiB")
        assertEquals(0, pool.liveSlabCount(), "no 64 KiB run was born for them")
        val mid = pool.acquire(10_000.bytes)
        assertEquals(16 * 1024, mid.capacity)
        val run = pool.acquire(20_000.bytes)
        assertEquals(64 * 1024, run.capacity)
        assertEquals(1, pool.liveSlabCount())
        held.forEach { pool.release(it) }
        pool.release(mid)
        pool.release(run)
    }

    @Test
    fun isPooledIoRunTellsAnIoRunFromEveryOtherBuffer() {
        val io = BufferPool.io
        val leased = io.acquire(100.bytes)
        assertTrue(leased.isPooledIoRun(), "the lease over a small-class run")
        io.release(leased)
        val raw = io.acquireRaw(100_000.bytes)
        assertTrue(raw.isPooledIoRun(), "a 128 KiB run, itself")
        io.releaseRaw(raw)
        val standalone = io.acquire(300_000.bytes)
        assertTrue(!standalone.isPooledIoRun(), "past the classes it is a standalone buffer")
        io.release(standalone)
        val other = BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 2, defaultBufferSize = 1024.bytes)
        val ours = other.acquire(100.bytes)
        assertTrue(!ours.isPooledIoRun(), "a buffer of another pool")
        other.release(ours)
        assertTrue(!BufferFactory.managed().allocate(16.bytes).isPooledIoRun())
        assertTrue(BufferFactory.Default.allocate(16.bytes).let { !it.isPooledIoRun() })
    }

    @Test
    fun aReadAboveARunIsPooledAndTakenAgainNotReallocated() {
        val pool = IoBufferPool()
        val first = pool.acquireRaw(100_000.bytes)
        assertEquals(LARGE, first.capacity)
        val address = first.nativeMemoryAccess?.nativeAddress
        pool.releaseRaw(first)
        val again = pool.acquireRaw((128 * 1024).bytes)
        assertEquals(LARGE, again.capacity)
        assertEquals(address, again.nativeMemoryAccess?.nativeAddress, "the same 128 KiB run came back, nothing was allocated")
        pool.releaseRaw(again)
        val past = pool.acquireRaw(200_000.bytes)
        assertEquals(200_000, past.capacity, "past the class it is a standalone buffer")
        pool.releaseRaw(past)
        pool.trim(0.bytes)
    }

    @Test
    fun aRunIsAViewTheCallerWritesAndReadsBack() {
        val pool = smallPool()
        val a = pool.acquireRaw(10.bytes)
        val b = pool.acquireRaw(10.bytes)
        assertEquals(4096, a.capacity)
        a.writeInt(0x01020304)
        b.writeInt(0x0A0B0C0D)
        a.resetForRead()
        b.resetForRead()
        assertEquals(0x01020304, a.readInt(), "writing one run must not disturb its neighbour")
        assertEquals(0x0A0B0C0D, b.readInt())
        pool.releaseRaw(a)
        pool.releaseRaw(b)
    }

    @Test
    fun aReleasedRunIsTakenAgainNotReallocated() {
        val pool = smallPool()
        val first = pool.acquireRaw(ByteCount.ZERO)
        pool.releaseRaw(first)
        val again = pool.acquireRaw(ByteCount.ZERO)
        assertTrue(again === first, "the one idle run on top of the stack comes back")
        pool.releaseRaw(again)
        val stats = pool.stats()
        assertEquals(1L, stats.poolMisses, "one slab birth, then hits")
        assertEquals(1L, stats.poolHits)
        assertEquals(1, pool.liveSlabCount())
    }

    @Test
    fun heldRunsAreDistinct() {
        val pool = smallPool()
        val held = List(10) { pool.acquireRaw(ByteCount.ZERO) }
        for (i in held.indices) for (j in i + 1 until held.size) assertNotSame(held[i], held[j])
        assertEquals(3, pool.liveSlabCount(), "10 runs need 3 slabs of 4")
        held.forEach { pool.releaseRaw(it) }
    }

    @Test
    fun aRequestAboveOneRunIsStandaloneAndNeverPooled() {
        val pool = smallPool()
        val big = pool.acquire(10_000.bytes)
        assertTrue(big.capacity >= 10_000)
        assertEquals(0, pool.liveSlabCount(), "no slab for a request above one run")
        pool.release(big)
        assertEquals(0, pool.idleRunCount())
    }

    @Test
    fun allocateKeepsTheRequestedByteOrder() {
        val pool = smallPool()
        val le = pool.allocate(64.bytes, ByteOrder.LITTLE_ENDIAN)
        assertEquals(ByteOrder.LITTLE_ENDIAN, le.byteOrder)
        le.freeNativeMemory()
        val be = pool.allocate(64.bytes, ByteOrder.BIG_ENDIAN)
        assertEquals(ByteOrder.BIG_ENDIAN, be.byteOrder)
        be.freeNativeMemory()
        assertEquals(1, pool.idleRunCount() / 4, "the big-endian handle went back to the pool as a run")
    }

    @Test
    fun trimFreesIdleSlabsAndNeverATouchedOne() {
        val pool = smallPool()
        val held = pool.acquireRaw(ByteCount.ZERO)
        val others = List(7) { pool.acquireRaw(ByteCount.ZERO) }
        others.forEach { pool.releaseRaw(it) }
        assertEquals(2, pool.liveSlabCount())
        pool.trim()
        assertEquals(1, pool.liveSlabCount(), "the slab holding a run in use stays; the all-idle one goes")
        held.writeInt(7)
        held.resetForRead()
        assertEquals(7, held.readInt(), "memory in use is intact after the trim")
        pool.releaseRaw(held)
        pool.trim()
        assertEquals(0, pool.liveSlabCount())
        assertEquals(0, pool.idleRunCount())
    }

    @Test
    fun trimKeepsUpToTheRequestedIdleBytes() {
        val pool = smallPool()
        val held = List(16) { pool.acquireRaw(ByteCount.ZERO) }
        held.forEach { pool.releaseRaw(it) }
        pool.trim(keep = (2 * 4 * 4096).bytes)
        assertTrue(pool.idleRunCount() <= 8, "at most 8 runs idle, was ${pool.idleRunCount()}")
        assertTrue(pool.idleRunCount() >= 4, "whole slabs only: stops once idle fits keep")
        assertEquals(pool.idleRunCount() / 4, pool.liveSlabCount())
    }

    @Test
    fun theIdleCapFreesSurplusSlabsOnRelease() {
        val pool = smallPool()
        val held = List(40) { pool.acquireRaw(ByteCount.ZERO) }
        assertEquals(10, pool.liveSlabCount())
        held.forEach { pool.releaseRaw(it) }
        assertTrue(pool.idleRunCount() <= 8, "cap is 8 runs, idle ${pool.idleRunCount()}")
        assertTrue(pool.liveSlabCount() <= 2)
    }

    @Test
    fun trimAfterTrimAndOnAnEmptyPoolAreNoOps() {
        val pool = smallPool()
        pool.trim()
        val run = pool.acquireRaw(ByteCount.ZERO)
        pool.releaseRaw(run)
        pool.trim()
        pool.trim()
        assertEquals(0, pool.liveSlabCount())
        val again = pool.acquireRaw(ByteCount.ZERO)
        pool.releaseRaw(again)
        assertEquals(1, pool.liveSlabCount())
    }

    // ------------------------------------------------------------------ hook

    private class RecordingHook : SlabHook {
        val born = ArrayList<Slab>()
        val retiring = ArrayList<Pair<Slab, SlabRetired>>()

        override fun born(slab: Slab) {
            born.add(slab)
        }

        override fun retiring(
            slab: Slab,
            done: SlabRetired,
        ) {
            retiring.add(slab to done)
        }
    }

    @Test
    fun attachReplaysLiveSlabsAndTellsOfNewOnes() {
        val pool = smallPool()
        val first = pool.acquireRaw(ByteCount.ZERO)
        val hook = RecordingHook()
        val handle = pool.attach(hook)
        assertEquals(1, hook.born.size, "the live slab is replayed")
        val held = List(4) { pool.acquireRaw(ByteCount.ZERO) }
        assertEquals(2, hook.born.size, "the slab born after the attach is announced once")
        assertEquals(setOf(0, 1), hook.born.map { it.index }.toSet())
        assertTrue(hook.born.all { it.size == (4 * 4096).bytes })
        handle.close()
        held.forEach { pool.releaseRaw(it) }
        pool.releaseRaw(first)
    }

    @Test
    fun aSlabWaitsForTheHookBeforeItsMemoryGoes() {
        val counting = CountingSlabFactory()
        val pool = IoBufferPool(runSize = 4096, runsPerSlab = 4, idleCapRuns = 8, slabFactory = counting)
        val hook = RecordingHook()
        pool.attach(hook)
        val run = pool.acquireRaw(ByteCount.ZERO)
        pool.releaseRaw(run)
        pool.trim()
        assertEquals(1, hook.retiring.size, "the slab is offered to the hook")
        assertEquals(0, counting.freed, "not freed until the hook answers")
        assertEquals(1, counting.made, "the slab is still held while retiring")
        hook.retiring[0].second.retired()
        assertEquals(1, counting.freed)
        hook.retiring[0].second.retired()
        assertEquals(1, counting.freed, "a second answer frees nothing twice")
    }

    @Test
    fun detachingFreesWhatWasWaitingOnTheHook() {
        val counting = CountingSlabFactory()
        val pool = IoBufferPool(runSize = 4096, runsPerSlab = 4, idleCapRuns = 8, slabFactory = counting)
        val hook = RecordingHook()
        val handle = pool.attach(hook)
        pool.releaseRaw(pool.acquireRaw(ByteCount.ZERO))
        pool.trim()
        assertEquals(0, counting.freed)
        handle.close()
        assertEquals(1, counting.freed, "nobody is left to answer, so the pool frees it")
    }

    @Test
    fun onlyOneHookAtATime() {
        val pool = smallPool()
        val first = pool.attach(RecordingHook())
        assertFailsWith<IllegalStateException> { pool.attach(RecordingHook()) }
        first.close()
        pool.attach(RecordingHook()).close()
    }

    @Test
    fun attachRefusesAPoolWithoutSlabs() {
        assertFailsWith<IllegalArgumentException> { BufferPool(maxPoolSize = 4).attach(RecordingHook()) }
    }

    private class CountingSlabFactory : BufferFactory {
        var made = 0
        var freed = 0

        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            made++
            val inner = BufferFactory.deterministic().allocate(size, byteOrder)
            return object : PlatformBuffer by inner {
                override fun freeNativeMemory() {
                    freed++
                    inner.freeNativeMemory()
                }
            }
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = BufferFactory.Default.wrap(array, byteOrder)
    }
}
