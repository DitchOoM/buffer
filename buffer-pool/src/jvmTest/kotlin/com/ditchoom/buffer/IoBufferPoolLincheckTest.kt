package com.ditchoom.buffer

import com.ditchoom.buffer.pool.IoBufferPool
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.Slab
import com.ditchoom.buffer.pool.SlabHook
import com.ditchoom.buffer.pool.SlabHookApi
import com.ditchoom.buffer.pool.SlabRetired
import com.ditchoom.buffer.pool.attach
import com.ditchoom.buffer.pool.rawPoolChecks
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

/**
 * Model checks [IoBufferPool]'s take, release, trim and retire together: a run is held by one caller at a time, every
 * run of a live slab is held or idle exactly once, and a slab's memory is freed exactly once and only after the hook
 * said so.
 *
 * Two runs to a slab and an idle cap of 2 make the interleavings reach the places that matter: a trim with the stack
 * out while another thread births a slab, a release that crosses the cap and frees a slab, a retire answered late.
 * The hook defers every `retired()` to an explicit [completeRetirement] operation, so the model also covers a slab that
 * sits in `Retiring` while the pool carries on.
 *
 * The slab memory is counted by a factory: its books must close at the end.
 */
@OptIn(RawPoolApi::class, SlabHookApi::class)
@Param(name = "keep", gen = IntGen::class, conf = "0:2")
class IoBufferPoolLincheckTest {
    private val factory = CountingSlabs()
    private val hints = AtomicInteger()
    private val pool =
        IoBufferPool(
            runSize = 16,
            runsPerSlab = 2,
            idleCapRuns = 2,
            slabFactory = factory,
            stripes = 2,
            stripeHint = { hints.getAndIncrement() },
        )
    private val held = ConcurrentLinkedDeque<PlatformBuffer>()
    private val pending = ConcurrentLinkedQueue<SlabRetired>()
    private val sharedHandOuts = AtomicInteger()
    private val holders =
        java.util.concurrent.atomic
            .AtomicIntegerArray(1024)

    init {
        pool.attach(
            object : SlabHook {
                override fun born(slab: Slab) = Unit

                override fun retiring(
                    slab: Slab,
                    done: SlabRetired,
                ) {
                    pending.add(done)
                }
            },
        )
    }

    @Operation
    fun take() {
        val run = pool.acquireRaw(ByteCount.ZERO)
        if (holders.incrementAndGet(pool.runIdOf(run)) != 1) sharedHandOuts.incrementAndGet()
        held.add(run)
    }

    /** Releases the most recently taken run still held. */
    @Operation
    fun giveBack() {
        val run = held.pollLast() ?: return
        holders.decrementAndGet(pool.runIdOf(run))
        pool.releaseRaw(run)
    }

    @Operation
    fun trim(
        @Param(name = "keep") runs: Int,
    ) {
        pool.trim((runs * 16).bytes)
    }

    /** The OS lets go of a slab the pool offered to the hook. */
    @Operation
    fun completeRetirement() {
        pending.poll()?.retired()
    }

    @Validate
    fun everyRunIsHeldOrIdleOnceAndEverySlabIsAccountedFor() {
        check(sharedHandOuts.get() == 0) { "${sharedHandOuts.get()} take(s) got a run another holder still held" }
        val ids = pool.idleRunIds()
        check(ids.size == ids.toSet().size) { "a run is in the free stack twice: $ids" }
        check(ids.size == pool.idleRunCount()) { "idle counter ${pool.idleRunCount()} but ${ids.size} runs in the stack" }
        val live = pool.liveSlabCount()
        check(live * 2 == held.size + ids.size) { "$live live slabs hold ${live * 2} runs: ${held.size} held + ${ids.size} idle" }
        check(held.none { h -> ids.any { pool.runIdOf(h) == it } }) { "a held run is also in the free stack" }
        val waiting = pool.retiringSlabCount()
        check(waiting == pending.size) { "$waiting slabs retiring but ${pending.size} answers owed" }
        check(factory.made.get() - factory.freed.get() == live + waiting) {
            "made ${factory.made}, freed ${factory.freed}, but $live live and $waiting retiring slabs"
        }
    }

    @Test
    fun takeReleaseTrimAndRetireNeverShareLoseOrDoubleFreeARun() {
        check(rawPoolChecks) { "run with -ea: the raw-release checks must be under model checking" }
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(3)
            .actorsBefore(2)
            .actorsAfter(1)
            .iterations(60)
            .invocationsPerIteration(1_500)
            .check(this::class)
    }

    private class CountingSlabs : BufferFactory {
        val made = AtomicInteger()
        val freed = AtomicInteger()

        override val allocatesNativeMemory: Boolean get() = false

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            made.incrementAndGet()
            val inner = BufferFactory.managed().allocate(size, byteOrder)
            val once = AtomicInteger()
            return object : PlatformBuffer by inner {
                override fun freeNativeMemory() {
                    check(once.incrementAndGet() == 1) { "a slab was freed twice" }
                    freed.incrementAndGet()
                }
            }
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = BufferFactory.managed().wrap(array, byteOrder)
    }
}
