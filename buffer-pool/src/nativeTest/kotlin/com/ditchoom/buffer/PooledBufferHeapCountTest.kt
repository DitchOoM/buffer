@file:OptIn(NativeRuntimeApi::class, ExperimentalStdlibApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker
import kotlin.native.runtime.GC
import kotlin.native.runtime.GCInfo
import kotlin.native.runtime.NativeRuntimeApi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration

/**
 * Kotlin/Native has no allocation counter, but the collector accounts each collection: the objects its sweep found less
 * those the previous one kept are every object allocated in between. This counts what one acquire + free of a pooled
 * handle costs. A counter that is an `AtomicInt` is an object of its own there, which is why the handle's reference count
 * and freed flag are one word kept in the handle (the handle alone for a single-threaded pool's, one `AtomicInt` more for
 * a shared one's: Kotlin/Native has no public field-level atomic).
 *
 * The counts are of a debug binary here, which allocates what the release one does for this code (the handle and its
 * counters are the same objects), plus the test's own loop; the bound is the handle and its counters, with a small allowance.
 */
class PooledBufferHeapCountTest {
    private fun objectsPerOp(op: () -> Unit): Double {
        repeat(WARM) { op() }
        val interval = GC.regularGCInterval
        val least = GC.minHeapBytes
        val per = ArrayList<Double>()
        try {
            GC.regularGCInterval = Duration.INFINITE
            GC.minHeapBytes = HELD_OFF
            GC.collect()
            while (per.size < ROUNDS) {
                GC.collect()
                val start = lastCollection()
                repeat(OPS) { op() }
                GC.collect()
                val end = lastCollection()
                if (end.epoch != start.epoch + 1) continue
                per += (found(end) - kept(start)).toDouble() / OPS
            }
        } finally {
            GC.minHeapBytes = least
            GC.regularGCInterval = interval
        }
        return per.sorted()[per.size / 2]
    }

    private fun lastCollection(): GCInfo = GC.lastGCInfo ?: fail("the collector reported no collection")

    private fun found(info: GCInfo): Long = info.sweepStatistics.values.sumOf { it.sweptCount + it.keptCount }

    private fun kept(info: GCInfo): Long = info.sweepStatistics.values.sumOf { it.keptCount }

    private fun cycle(mode: ThreadingMode): () -> Unit {
        val pool = BufferPool(mode, maxPoolSize = 8, defaultBufferSize = 4096.bytes)
        return {
            val buffer = pool.acquire(4096.bytes) as PlatformBuffer
            buffer.freeNativeMemory()
        }
    }

    @Test
    fun aHandleIsOneObjectWhetherSharedOrNot() {
        val single = objectsPerOp(cycle(ThreadingMode.SingleThreaded))
        val shared = objectsPerOp(cycle(ThreadingMode.MultiThreaded))
        println("[heap count] pooled handle acquire+free: SingleThreaded $single objects/op, MultiThreaded $shared objects/op")
        // Was 3 and 3: the handle and two AtomicInt objects, in either mode.
        assertTrue(single < 1.5, "a single-threaded handle allocated $single objects an operation, expected 1")
        assertTrue(shared < 1.5, "a shared handle allocated $shared objects an operation, expected 1")
    }

    @OptIn(ObsoleteWorkersApi::class)
    @Test
    fun slicesTakenAndDroppedOnFourWorkersReturnTheChunkOnce() {
        val pool = BufferPool(ThreadingMode.MultiThreaded, maxPoolSize = 4, defaultBufferSize = 64.bytes)
        val parent = pool.acquire(64.bytes) as PlatformBuffer
        parent.writeByte(42)
        val workers = List(4) { Worker.start() }
        val done =
            workers.map { worker ->
                worker.execute(TransferMode.SAFE, { parent }) { shared ->
                    var ok = 0
                    repeat(20_000) {
                        val slice = shared.slice() as PlatformBuffer
                        slice.freeNativeMemory()
                        ok++
                    }
                    ok
                }
            }
        done.forEach { assertEquals(20_000, it.result) }
        workers.forEach { it.requestTermination().result }
        parent.freeNativeMemory()
        // The count came back to zero exactly once: two acquires get two different chunks.
        val a = pool.acquire(64.bytes)
        val b = pool.acquire(64.bytes)
        a.writeByte(1)
        b.writeByte(2)
        a.resetForRead()
        assertEquals(1, a.readByte())
        pool.trim()
    }

    private companion object {
        const val WARM = 20_000
        const val OPS = 10_000
        const val ROUNDS = 8
        const val HELD_OFF = 2L shl 30
    }
}
