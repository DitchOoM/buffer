package com.ditchoom.buffer

import com.ditchoom.buffer.pool.IoBufferPool
import com.ditchoom.buffer.pool.RawPoolApi
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `trim` racing `acquire` and `release`, forced rather than hoped for: the pool's test seams run code at the two points
 * where a trim is most exposed, with the free stack swapped out (before the retire decision) and after the decision
 * (before the push-back). The other thread acts there, in the window, and the pool must come out whole.
 *
 * Whole means: no run is in the stack twice or in the stack while a caller holds it, the idle counter matches the
 * stack, every live slab's runs are held or idle, and a run in use is never freed.
 */
@OptIn(RawPoolApi::class)
class IoBufferPoolTrimRaceTest {
    private val runSize = 4096
    private val perSlab = 4

    private fun pool(cap: Int = 64) = IoBufferPool(runSize = runSize, runsPerSlab = perSlab, idleCapRuns = cap)

    private fun IoBufferPool.assertWhole(held: Collection<PlatformBuffer>) {
        val ids = idleRunIds()
        assertEquals(ids.size, ids.toSet().size, "a run is in the stack twice: $ids")
        assertEquals(ids.size, idleRunCount(), "the idle counter drifted from the stack")
        assertEquals(liveSlabCount() * perSlab, held.size + ids.size, "every run of a live slab is held or idle")
        assertEquals(held.size, held.toSet().size)
    }

    private fun idleSlabsOf(pool: IoBufferPool): Int {
        // Two slabs idle, nothing held.
        val runs = List(2 * perSlab) { pool.acquireRaw(ByteCount.ZERO) }
        runs.forEach { pool.releaseRaw(it) }
        return pool.liveSlabCount()
    }

    @Test
    fun anAcquireWhileTheStackIsOutBirthsASlabAndKeepsItsRun() {
        val pool = pool()
        assertEquals(2, idleSlabsOf(pool))
        var inWindow: PlatformBuffer? = null
        pool.onTrimDetached = {
            // The other thread, with the whole stack out: it must not see a run that the trim holds.
            thread { inWindow = pool.acquireRaw(ByteCount.ZERO) }.join()
            assertEquals(3, pool.liveSlabCount(), "an empty stack means a new slab, not a stolen run")
        }
        pool.trim()
        pool.onTrimDetached = null
        val got = inWindow!!
        // The trim retired the two idle slabs and kept the new one, which holds the caller's run.
        assertEquals(1, pool.liveSlabCount())
        pool.assertWhole(listOf(got))
        got.writeInt(42)
        got.resetForRead()
        assertEquals(42, got.readInt(), "a run taken during a trim is intact after it")
        pool.releaseRaw(got)
        pool.assertWhole(emptyList())
    }

    @Test
    fun aReleaseWhileTheStackIsOutIsNeitherLostNorDuplicated() {
        val pool = pool()
        val held = List(perSlab) { pool.acquireRaw(ByteCount.ZERO) }
        val extra = List(perSlab) { pool.acquireRaw(ByteCount.ZERO) }
        extra.forEach { pool.releaseRaw(it) }
        // One slab idle, one fully held. During the trim, a held run comes back.
        val back = held[0]
        pool.onTrimDecided = {
            thread { pool.releaseRaw(back) }.join()
        }
        pool.trim()
        pool.onTrimDecided = null
        pool.assertWhole(held.drop(1))
        assertEquals(1, pool.liveSlabCount(), "the idle slab went; the one with live runs stays")
        held.drop(1).forEach { pool.releaseRaw(it) }
        pool.assertWhole(emptyList())
    }

    @Test
    fun aRunReturnedAfterTheDecisionKeepsItsSlabAlive() {
        val pool = pool()
        val runs = List(perSlab) { pool.acquireRaw(ByteCount.ZERO) }
        val last = runs.last()
        runs.dropLast(1).forEach { pool.releaseRaw(it) }
        // Three of four runs idle: the slab is not fully idle, so the trim leaves it, and the last run's return in
        // the window must find its slab alive.
        pool.onTrimDecided = { pool.releaseRaw(last) }
        pool.trim()
        pool.onTrimDecided = null
        assertEquals(1, pool.liveSlabCount())
        pool.assertWhole(emptyList())
        // Now fully idle, and the next trim takes it.
        pool.trim()
        assertEquals(0, pool.liveSlabCount())
    }

    @Test
    fun aTakeBetweenDetachAndPushBackNeverGetsARunTheTrimStillHolds() {
        val pool = pool()
        idleSlabsOf(pool)
        val taken = ArrayList<PlatformBuffer>()
        pool.onTrimDecided = {
            // Stack is out and the idle slabs are retiring: every take here is a fresh slab's run.
            repeat(6) { taken += pool.acquireRaw(ByteCount.ZERO) }
        }
        pool.trim()
        pool.onTrimDecided = null
        assertEquals(2, pool.liveSlabCount(), "6 runs need 2 new slabs; the 2 idle ones are gone")
        pool.assertWhole(taken)
        assertFalse(taken.any { run -> taken.count { it === run } > 1 })
        taken.forEach { pool.releaseRaw(it) }
    }

    @Test
    fun trimDrainsEveryStripeAndATakeStealsFromAnother() {
        // Hints 0..3 put each thread on its own stripe (hint * golden ratio lands the four in distinct stripes or not;
        // either way the runs are spread by who releases them).
        var hint = 0
        val pool = IoBufferPool(runSize = runSize, runsPerSlab = perSlab, idleCapRuns = 64, stripes = 4, stripeHint = { hint })
        val runs = List(4 * perSlab) { pool.acquireRaw(ByteCount.ZERO) }
        runs.forEachIndexed { i, run ->
            hint = i / perSlab
            pool.releaseRaw(run)
        }
        pool.assertWhole(emptyList())
        // A take on a stripe that holds nothing steals from the others rather than birthing a slab.
        val slabs = pool.liveSlabCount()
        hint = 7
        val stolen = pool.acquireRaw(ByteCount.ZERO)
        assertEquals(slabs, pool.liveSlabCount(), "an empty home stripe steals instead of allocating")
        pool.releaseRaw(stolen)
        pool.trim()
        assertEquals(0, pool.liveSlabCount(), "trim empties every stripe")
        assertEquals(0, pool.idleRunCount())
    }

    @Test
    fun hammeringTrimAgainstAcquireReleaseKeepsEveryRunAccountedFor() {
        val pool = pool(cap = 8)
        val stop =
            java.util.concurrent.atomic
                .AtomicBoolean(false)
        val failure =
            java.util.concurrent.atomic
                .AtomicReference<Throwable?>(null)
        val workers =
            List(4) { n ->
                thread {
                    try {
                        val mine = ArrayList<PlatformBuffer>()
                        var i = 0
                        while (!stop.get()) {
                            if (mine.size < 6 && (i++ + n) % 3 != 0) {
                                val run = pool.acquireRaw(ByteCount.ZERO)
                                run.writeInt(n)
                                mine += run
                            } else if (mine.isNotEmpty()) {
                                val run = mine.removeAt(mine.size - 1)
                                run.resetForRead()
                                check(run.readInt() == n) { "another holder wrote into a run this thread holds" }
                                pool.releaseRaw(run)
                            }
                        }
                        mine.forEach { pool.releaseRaw(it) }
                    } catch (t: Throwable) {
                        failure.set(t)
                    }
                }
            }
        val trimmer =
            thread {
                try {
                    while (!stop.get()) {
                        pool.trim()
                        pool.trim(keep = (2 * perSlab * runSize).bytes)
                    }
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }
        Thread.sleep(1_500)
        stop.set(true)
        (workers + trimmer).forEach { it.join(30_000) }
        assertTrue((workers + trimmer).none { it.isAlive }, "a worker is stuck")
        failure.get()?.let { throw it }
        pool.assertWhole(emptyList())
    }
}
