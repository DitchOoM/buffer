@file:Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops a counter's previous value on purpose
@file:OptIn(SlabHookApi::class)

package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.nativeMemoryAccess
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicIntArray
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.AtomicLongArray
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * [BufferPool.io]: the process's OS-I/O memory. Native, page-aligned runs of 64 KiB carved from 1 MiB slabs.
 *
 * ## Shape
 *
 * - A **slab** is one 1 MiB native allocation (aligned to a 16 KiB page) cut into [runsPerSlab] **runs**. A run is
 *   made once, at slab birth, as a view that every later take reuses, so a take allocates nothing. A slab comes from
 *   `BufferFactory.deterministic()` (JVM 21+: one `Arena.ofShared` per slab, never `ofAuto`; Unsafe on JVM 17 and Android;
 *   malloc, NSMutableData, ArrayBuffer or linear memory elsewhere), over-allocated by one 16 KiB page and aligned inside,
 *   instead of an aligned-allocation call that only some of those backends offer.
 * - The free runs are [STRIPES] lock-free stacks (a stamped head over run ids, `slab index shl 4 or run`; every
 *   successful CAS bumps the stamp, so a stale pop, the ABA of a reused node, fails, as in [BufferSlots]). A thread
 *   takes from and returns to the stripe its identity hashes to, and steals from the others when its own is empty.
 *   One stack made four threads queue on one cache line (JFR of 4-thread mixed churn: popRun, the head CAS and the
 *   head load were the pool's samples); stripes spread them, and each stripe's head, idle count and hit count sit 128 B apart.
 * - A take that finds the stack empty births a slab: it keeps one run and pushes the rest. Concurrent misses may
 *   each birth one; the idle cap frees the surplus.
 * - The pool keeps at most [idleCapRuns] runs idle (16 MiB). Past it, a release frees slabs whose runs are all idle.
 *   [trim] does the same down to any `keep`.
 *
 * ## Trim
 *
 * [trim] swaps every stripe's stack out, one exchange each, and counts the free runs by slab. A slab whose every run is in
 * those chains has no holder (runs in use, in flight or shared are never in the stack), so it moves
 * `Live` to `Retiring` and is freed, through the [SlabHook] when one is attached. Everything else is pushed back to its stripe.
 * A take that races a trim finds the stack briefly empty and births a slab: bounded, and only during a trim.
 *
 * ## Sizes
 *
 * The public acquire serves the smallest class that holds the request, never less than the 2 KiB floor: up to 4 KiB
 * from the 4 KiB class, up to 16 KiB from the 16 KiB class (the 256 B and 1 KiB classes are below the floor, so only
 * [takeSmall] reaches them), up to one run (64 KiB) a run, and up to 128 KiB the class above a run. Five idle
 * connection buffers of 2 KiB cost 20 KiB, not 320 KiB. Only a request past 128 KiB is a standalone native buffer,
 * which goes straight back to the factory on release and is not pooled. The classes are not announced to a [SlabHook]:
 * a transport sees them as foreign memory, and only a full run is a registered slab run. A [ChainedWriteBuffer] takes
 * its links as runs ([takeRun]), whatever the size it asks for.
 *
 * ## Small runs
 *
 * A value that is held (a message queued for a retransmit) and is far smaller than a run would pin 64 KiB. The pool
 * keeps four small classes (256 B, 1 KiB, 4 KiB, 16 KiB), each its own set of slabs of 16 runs made by this same
 * class: [takeSmall] hands out the smallest that fits, and [release] routes a small run home from any holder. They
 * have no stripes, are not announced to a [SlabHook] (a transport sees their bytes as foreign memory), and are
 * trimmed with the pool. [ChainedWriteBuffer] uses them to compact a held value at seal.
 */
@OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)
internal class IoBufferPool(
    private val runSize: Int = RUN_SIZE,
    private val runsPerSlab: Int = RUNS_PER_SLAB,
    private val idleCapRuns: Int = IDLE_CAP_RUNS,
    private val slabFactory: BufferFactory = BufferFactory.deterministic(),
    private val watchMemoryPressure: Boolean = false,
    stripes: Int = STRIPES,
    private val stripeHint: () -> Int = ::currentThreadHint,
    smallRunSizes: IntArray = SMALL_RUN_SIZES,
    private val slabAlign: Long = PAGE,
    /** False for a small-run class: its slabs are not announced to a [SlabHook] and its runs are not slab runs. */
    internal val hooked: Boolean = true,
    /** The pool this one is a class of. */
    front: IoBufferPool? = null,
) : BufferPool {
    /** The pool a caller took a run of this one from: itself, or the one it is a class of. */
    internal val front: IoBufferPool = front ?: this

    init {
        require(stripes > 0 && stripes and (stripes - 1) == 0) { "stripes must be a power of two, was $stripes" }
    }

    private val slabSize = runSize * runsPerSlab

    /**
     * Small-run classes, smallest first: slabs of [SMALL_RUNS_PER_SLAB] runs of 256 B up to 16 KiB, for a value that is
     * held and is far smaller than a run ([takeSmall]). Their runs return here through [giveBack], so a holder needs
     * no knowledge of the class. They are not announced to a [SlabHook]: a transport sees them as foreign memory.
     */
    private val smalls: Array<IoBufferPool> =
        Array(smallRunSizes.size) { i ->
            val size = smallRunSizes[i]
            IoBufferPool(
                runSize = size,
                runsPerSlab = SMALL_RUNS_PER_SLAB,
                idleCapRuns = maxOf(SMALL_IDLE_CAP_BYTES / size, SMALL_RUNS_PER_SLAB),
                slabFactory = slabFactory,
                stripes = 1,
                stripeHint = stripeHint,
                smallRunSizes = IntArray(0),
                slabAlign = SMALL_ALIGN,
                hooked = false,
                front = this,
            )
        }

    /**
     * The class above one run: a read wants more than 64 KiB (an adaptive read grows to 128 KiB), and a standalone buffer
     * that goes straight back to the factory on release is a fresh allocation for every such read. One class of 128 KiB
     * runs, 8 to a 1 MiB slab, made by this same class; not announced to a [SlabHook], trimmed with the pool.
     */
    private val larges: Array<IoBufferPool> =
        if (smallRunSizes.isEmpty() || runSize != RUN_SIZE) {
            emptyArray()
        } else {
            arrayOf(
                IoBufferPool(
                    runSize = LARGE_RUN_SIZE,
                    runsPerSlab = LARGE_RUNS_PER_SLAB,
                    idleCapRuns = LARGE_IDLE_CAP_RUNS,
                    slabFactory = slabFactory,
                    stripes = 1,
                    stripeHint = stripeHint,
                    smallRunSizes = IntArray(0),
                    hooked = false,
                    front = this,
                ),
            )
        }

    override val threadingMode: ThreadingMode get() = ThreadingMode.MultiThreaded

    override val allocatesNativeMemory: Boolean get() = true

    /** The free runs: a stamp over the top run id. */
    private val heads = AtomicLongArray(stripes * STRIDE).also { for (i in 0 until stripes) it.storeAt(i * STRIDE, EMPTY_HEAD) }

    /** Free runs per stripe, for the cap and the stats. A hint while a trim has a stack out: trim itself walks the chains. */
    private val idles = AtomicIntArray(stripes * STRIDE)

    /** Takes served from a stripe's stack, per stripe so counting them shares no line between threads. */
    private val hitCounts = AtomicLongArray(stripes * STRIDE)

    private val stripeMask = stripes - 1

    /** Slabs by index; replaced whole (copy on write) on the rare birth and free. */
    private val table = AtomicReference<Array<IoSlab?>>(arrayOfNulls(INITIAL_TABLE))

    private val hook = AtomicReference<SlabHook?>(null)

    private val misses = AtomicLong(0L)
    private val peakRuns = AtomicInt(0)
    private val liveRuns = AtomicInt(0)

    /** Only one thread enforces the idle cap at a time; the rest skip. */
    private val enforcing = AtomicInt(0)

    /** The idle level past which a release tries the cap: lifted after a try that could free nothing (fragmented). */
    private val capGate = AtomicInt(idleCapRuns)

    /** A stripe holding more than its share of the cap checks the whole pool against it. */
    private val stripeShareOfCap = idleCapRuns / (stripes)

    private val lender = PoolLender(this)
    private val generations = AtomicInt(0)
    private val rawOut = AtomicInt(0)

    // ---------------------------------------------------------------- take

    override fun acquire(minSize: ByteCount): ReadWriteBuffer =
        PooledBuffer(
            takeUnwrapped(minSize.toIntOrThrow()),
            lender,
            generations.fetchAndAdd(1) + 1,
        )

    /** As [acquire], from the smallest class that holds [minSize], the 256 B and 1 KiB classes included. */
    internal fun acquireSmall(minSize: Int): ReadWriteBuffer =
        PooledBuffer(
            takeSmall(minSize) ?: takeUnwrapped(minSize),
            lender,
            generations.fetchAndAdd(1) + 1,
        )

    @RawPoolApi
    override fun acquireRaw(minSize: ByteCount): PlatformBuffer {
        val buffer = takeUnwrapped(minSize.toIntOrThrow())
        if (rawPoolChecks) {
            val _ = rawOut.fetchAndAdd(1)
        }
        return buffer
    }

    /**
     * What [acquire] and [acquireRaw] hand out, with no wrapper, returned with [release] exactly once: the smallest class
     * that holds the request (never less than the 2 KiB floor, so 4 KiB or 16 KiB below a run), a run, or the class above
     * one run up to 128 KiB. Only a request past all of them is a standalone native buffer.
     */
    internal fun takeUnwrapped(minSize: Int): PlatformBuffer {
        if (smalls.isNotEmpty()) {
            val want = maxOf(minSize, MIN_ALLOCATION)
            for (small in smalls) if (want <= small.runSize && small.runSize < runSize) return small.takeRun(want)
            if (minSize > runSize) for (large in larges) if (minSize <= large.runSize) return large.takeRun(minSize)
        }
        return takeRun(minSize)
    }

    /** A run of exactly this pool's size (or a standalone native buffer above one run): what a chain's links are made of. */
    internal fun takeRun(minSize: Int): PlatformBuffer {
        if (minSize > runSize) {
            val _ = misses.fetchAndAdd(1L)
            return allocateOrReclaim { slabFactory.allocate(minSize.bytes) }
        }
        val home = homeStripe()
        val run = popRun(home)
        val taken =
            if (run != null) {
                run
            } else {
                val _ = misses.fetchAndAdd(1L)
                birthSlab(home)
            }
        if (rawPoolChecks) check(taken.out.compareAndSet(0, 1)) { "io run handed out while still out" }
        taken.taken()
        taken.resetForWrite()
        return taken
    }

    /**
     * A run of the smallest class that holds [size] bytes (capacity at most four times [size] above 256 B), or null when
     * [size] is past the largest class. Returned with [release], like any run of this pool.
     */
    internal fun takeSmall(size: Int): PlatformBuffer? {
        for (small in smalls) if (size <= small.runSize) return small.takeRun(size)
        return null
    }

    override fun allocate(
        size: ByteCount,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        val buffer = acquire(size)
        if (buffer is PlatformBuffer && buffer.byteOrder == byteOrder) return buffer
        release(buffer)
        return allocateOrReclaim { slabFactory.allocate(maxOf(size.toIntOrThrow(), MIN_ALLOCATION).bytes, byteOrder) }
    }

    override fun wrap(
        array: ByteArray,
        byteOrder: ByteOrder,
    ): PlatformBuffer = slabFactory.wrap(array, byteOrder)

    /** The stripe this thread starts at: a mix of its identity, so threads spread over the stripes. */
    private fun homeStripe(): Int {
        if (stripeMask == 0) return 0
        val h = stripeHint() * GOLDEN
        return (h ushr 16) and stripeMask
    }

    /** A run from [home]'s stack, else one stolen from another stripe's; null when every stack is empty. */
    private fun popRun(home: Int): IoRun? {
        var stripe = home
        var tried = 0
        while (true) {
            val run = popStripe(stripe)
            if (run != null) {
                val _ = hitCounts.fetchAndAddAt(home * STRIDE, 1L)
                return run
            }
            if (++tried > stripeMask) return null
            stripe = (stripe + 1) and stripeMask
        }
    }

    private fun popStripe(stripe: Int): IoRun? {
        val at = stripe * STRIDE
        while (true) {
            val seen = heads.loadAt(at)
            val top = topOf(seen)
            if (top == NO_RUN) return null
            // A top whose slab is gone means the head already moved: the CAS below would fail, so look again.
            val run = runAt(top) ?: continue
            if (heads.compareAndSetAt(at, seen, packHead(stampOf(seen) + 1, run.next))) {
                val _ = idles.fetchAndAddAt(at, -1)
                return run
            }
        }
    }

    // ---------------------------------------------------------------- release

    override fun release(buffer: ReadWriteBuffer) {
        val raw =
            when (buffer) {
                is PooledBuffer ->
                    when {
                        buffer.pool === this -> buffer.takeBack() ?: return
                        else ->
                            throw IllegalArgumentException(
                                "Cannot release a buffer to a different pool than the one it was acquired from",
                            )
                    }
                is TrackedSlice -> return buffer.releaseToPool()
                is IoRun -> buffer
                is CheckedBuffer -> throw RawReleaseException.LentView()
                is PlatformBuffer -> buffer
                else -> return
            }
        giveBack(raw)
    }

    @RawPoolApi
    override fun releaseRaw(buffer: PlatformBuffer) {
        if (buffer is PooledBuffer) throw RawReleaseException.PooledHandle()
        if (buffer is CheckedBuffer && buffer !is IoRun) throw RawReleaseException.LentView()
        if (rawPoolChecks) {
            if (buffer is IoRun && buffer.pool === this && buffer.out.load() == 0) throw RawReleaseException.AlreadyCached()
            if (rawOut.fetchAndAdd(-1) <= 0) {
                val _ = rawOut.fetchAndAdd(1)
                throw RawReleaseException.MoreReleasesThanAcquires()
            }
        }
        giveBack(buffer)
    }

    private fun giveBack(buffer: PlatformBuffer) {
        if (buffer is IoRun && buffer.pool !== this) {
            val owner = buffer.pool
            if (smalls.any { it === owner } || larges.any { it === owner }) {
                owner.giveBack(buffer)
                return
            }
        }
        if (buffer !is IoRun || buffer.pool !== this) {
            // A standalone native buffer (above one run), or foreign memory: it was never pooled here.
            buffer.freeNativeMemory()
            return
        }
        if (rawPoolChecks) check(buffer.out.compareAndSet(1, 0)) { "io run released twice" }
        buffer.givenBack() // before the push, which publishes it to the next owner
        val home = homeStripe()
        push(home, buffer)
        // The cheap test is this stripe's own count; only when it is a stripe's share of the cap is the sum taken.
        if (idles.fetchAndAddAt(home * STRIDE, 1) + 1 > stripeShareOfCap && idleRunCount() > capGate.load()) enforceIdleCap()
    }

    private fun push(
        stripe: Int,
        run: IoRun,
    ) {
        val id = run.id
        val at = stripe * STRIDE
        while (true) {
            val seen = heads.loadAt(at)
            run.next = topOf(seen)
            if (heads.compareAndSetAt(at, seen, packHead(stampOf(seen) + 1, id))) return
        }
    }

    // ---------------------------------------------------------------- slabs

    private fun birthSlab(home: Int): IoRun {
        val backing = allocateOrReclaim { slabFactory.allocate((slabSize + slabAlign).bytes) }
        val address = reachableAddress(backing)
        val offset = ((slabAlign - (address and (slabAlign - 1L))) and (slabAlign - 1L)).toInt()
        val slab = IoSlab(backing, address + offset, slabSize)
        slab.runs =
            Array(runsPerSlab) { k ->
                backing.position(offset + k * runSize)
                backing.setLimit(offset + (k + 1) * runSize)
                IoRun(backing.slice(), slab, this, k, runSize)
            }
        register(slab)
        liveRuns.fetchAndAdd(runsPerSlab).let { raisePeak(it + runsPerSlab) }
        if (watchMemoryPressure) startMemoryPressureTrimming()
        // The hook hears of the slab before any of its runs is visible.
        if (hooked) hook.load()?.let { announce(slab, it) }
        val _ = idles.fetchAndAddAt(home * STRIDE, runsPerSlab - 1)
        for (k in runsPerSlab - 1 downTo 1) push(home, slab.runs[k])
        return slab.runs[0]
    }

    /**
     * Where [backing] starts, or 0 where its address cannot be read: JS, and a JVM below 21 (or an Android unit test on the
     * host's JVM) that does not open `java.nio`. The address only aligns the slab and tells a [SlabHook] where it is, so a
     * pool without one works, with its runs at whatever alignment the allocation has.
     */
    private fun reachableAddress(backing: PlatformBuffer): Long =
        try {
            backing.nativeMemoryAccess?.nativeAddress ?: 0L
        } catch (_: UnsupportedOperationException) {
            0L
        }

    private fun raisePeak(reached: Int) {
        while (true) {
            val current = peakRuns.load()
            if (reached <= current || peakRuns.compareAndSet(current, reached)) return
        }
    }

    private fun register(slab: IoSlab) {
        while (true) {
            val current = table.load()
            var index = current.indexOfFirst { it == null }
            val next = if (index >= 0) current.copyOf() else current.copyOf(current.size * 2).also { index = current.size }
            slab.index = index
            next[index] = slab
            if (table.compareAndSet(current, next)) return
        }
    }

    private fun unregister(slab: IoSlab) {
        while (true) {
            val current = table.load()
            if (current[slab.index] !== slab) return
            val next = current.copyOf()
            next[slab.index] = null
            if (table.compareAndSet(current, next)) return
        }
    }

    private fun runAt(id: Int): IoRun? {
        val slab = table.load().getOrNull(id ushr RUN_BITS) ?: return null
        return slab.runs.getOrNull(id and RUN_MASK)
    }

    private fun announce(
        slab: IoSlab,
        to: SlabHook,
    ) {
        while (true) {
            val told = slab.announcedTo.load()
            if (told === to) return
            if (slab.announcedTo.compareAndSet(told, to)) {
                to.born(Slab(slab))
                return
            }
        }
    }

    // ---------------------------------------------------------------- trim

    override fun trim(keep: ByteCount) {
        for (small in smalls) small.trimTo(0L)
        for (large in larges) large.trimTo(0L)
        trimTo(keep.inWholeBytes)
    }

    private fun enforceIdleCap() {
        if (!enforcing.compareAndSet(0, 1)) return
        try {
            trimTo(idleCapRuns.toLong() * runSize)
            val after = idleRunCount()
            // Nothing left to free at this level (runs of live slabs interleave with held ones): look again only
            // once a slab's worth more has come back, instead of walking the stack on every release.
            capGate.store(if (after > idleCapRuns) after + runsPerSlab else idleCapRuns)
        } finally {
            enforcing.store(0)
        }
    }

    private fun trimTo(keepBytes: Long) {
        // Exchange every stripe's stack out. The chains are ours alone: a stale popper reads a link only inside a CAS
        // that then fails on the stamp.
        val chains = IntArray(stripeMask + 1) { stripe -> detach(stripe) }
        if (chains.all { it == NO_RUN }) return
        onTrimDetached?.invoke()
        val slabs = table.load()
        val counts = IntArray(slabs.size)
        for (chain in chains) {
            var id = chain
            while (id != NO_RUN) {
                val run = runAt(id)!!
                counts[run.slab.index]++
                id = run.next
            }
        }
        // Retire whole slabs while more than keepBytes is idle.
        var retiring: ArrayList<IoSlab>? = null
        var idleBytes = idleRunCount().toLong() * runSize
        for (index in slabs.indices) {
            if (idleBytes <= keepBytes) break
            val slab = slabs[index] ?: continue
            if (counts[index] == runsPerSlab && slab.state.compareAndSet(LIVE, RETIRING)) {
                (retiring ?: ArrayList<IoSlab>().also { retiring = it }).add(slab)
                idleBytes -= slabSize
                val _ = liveRuns.fetchAndAdd(-runsPerSlab)
            }
        }
        onTrimDecided?.invoke()
        // Everything else goes back to the stripe it came from, reading each link before the push rewrites it. A
        // retired slab's runs leave the idle count here.
        for (stripe in chains.indices) {
            var id = chains[stripe]
            while (id != NO_RUN) {
                val run = runAt(id)!!
                val next = run.next
                if (run.slab.state.load() == LIVE) {
                    push(stripe, run)
                } else {
                    val _ = idles.fetchAndAddAt(stripe * STRIDE, -1)
                }
                id = next
            }
        }
        retiring?.forEach { retire(it) }
    }

    /** Swaps [stripe]'s stack out for an empty one and returns its top. */
    private fun detach(stripe: Int): Int {
        val at = stripe * STRIDE
        while (true) {
            val seen = heads.loadAt(at)
            val top = topOf(seen)
            if (top == NO_RUN) return NO_RUN
            if (heads.compareAndSetAt(at, seen, packHead(stampOf(seen) + 1, NO_RUN))) return top
        }
    }

    private fun retire(slab: IoSlab) {
        val attached = hook.load()
        if (attached != null && slab.announcedTo.load() === attached) {
            attached.retiring(Slab(slab)) { free(slab) }
        } else {
            free(slab)
        }
    }

    private fun free(slab: IoSlab) {
        if (!slab.state.compareAndSet(RETIRING, FREED)) return
        unregister(slab)
        slab.backing.freeNativeMemory()
    }

    // ---------------------------------------------------------------- hook

    internal fun attachHook(newHook: SlabHook): AutoCloseable {
        check(hook.compareAndSet(null, newHook)) { "a SlabHook is already attached to the io pool" }
        for (slab in table.load()) if (slab != null && slab.state.load() == LIVE) announce(slab, newHook)
        return AutoCloseable { detach(newHook) }
    }

    private fun detach(old: SlabHook) {
        if (!hook.compareAndSet(old, null)) return
        // A slab that was waiting for the hook's answer is freed now: nobody is left to give it.
        for (slab in table.load()) {
            if (slab == null) continue
            if (slab.state.load() == RETIRING) free(slab)
            // Another thread clearing the announcement first is fine: it is cleared either way.
            val _ = slab.announcedTo.compareAndSet(old, null)
        }
    }

    // ---------------------------------------------------------------- stats

    override fun stats(): PoolStats {
        var hit = 0L
        for (stripe in 0..stripeMask) hit += hitCounts.loadAt(stripe * STRIDE)
        val miss = misses.load()
        return PoolStats(
            totalAllocations = hit + miss,
            poolHits = hit,
            poolMisses = miss,
            currentPoolSize = idleRunCount(),
            peakPoolSize = peakRuns.load(),
        )
    }

    /** Live slabs, whatever their runs are doing: for tests and diagnostics. */
    internal fun liveSlabCount(): Int = table.load().count { it != null && it.state.load() == LIVE }

    /** Test seams: run inside [trim] with the stack detached (before the count) and after the retire decision (before the push-back). */
    internal var onTrimDetached: (() -> Unit)? = null
    internal var onTrimDecided: (() -> Unit)? = null

    /** Ids of the runs in the free stack, walked; only meaningful while nothing else touches the pool. */
    internal fun idleRunIds(): List<Int> {
        val ids = ArrayList<Int>()
        val limit = liveRuns.load() + runsPerSlab
        for (stripe in 0..stripeMask) {
            var id = topOf(heads.loadAt(stripe * STRIDE))
            while (id != NO_RUN && ids.size <= limit) {
                ids.add(id)
                id = runAt(id)!!.next
            }
        }
        return ids
    }

    /** The free-stack id of a run this pool made, for tests. */
    internal fun runIdOf(buffer: PlatformBuffer): Int = (buffer as IoRun).id

    /** Slabs the pool has handed to the hook and not yet freed (waiting for `retired()`). */
    internal fun retiringSlabCount(): Int = table.load().count { it != null && it.state.load() == RETIRING }

    /**
     * Runs of each size handed out and not given back: every live slab's runs less the idle ones, this pool's size class and
     * each small and large class. Atomics read once each: exact when nothing takes, gives back or trims meanwhile.
     */
    internal fun runsOutBySize(): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>(1 + smalls.size + larges.size)
        out += runSize to (liveRuns.load() - idleRunCount()).coerceAtLeast(0)
        for (small in smalls) out += small.runSize to (small.liveRuns.load() - small.idleRunCount()).coerceAtLeast(0)
        for (large in larges) out += large.runSize to (large.liveRuns.load() - large.idleRunCount()).coerceAtLeast(0)
        return out
    }

    /** Runs idle in the stack right now (a snapshot). */
    internal fun idleRunCount(): Int {
        var sum = 0
        for (stripe in 0..stripeMask) sum += idles.loadAt(stripe * STRIDE)
        return sum.coerceAtLeast(0)
    }

    companion object {
        const val RUN_SIZE: Int = 64 * 1024
        const val RUNS_PER_SLAB: Int = 16
        const val IDLE_CAP_RUNS: Int = 256

        /** Free stacks the runs are spread over, a power of two: each thread works one and steals from the others. */
        const val STRIPES: Int = 4

        /** Array slots between two stripes' words, so no two share a cache line (16 longs = 128 B). */
        private const val STRIDE = 16
        private const val GOLDEN = -1640531535

        /** The least an allocate answers, kept even for a request of 0. */
        const val MIN_ALLOCATION: Int = 2 * 1024

        private const val PAGE: Long = 16 * 1024L

        /** Run sizes of the small classes (four times apart), and how many runs a slab of one holds. */
        val SMALL_RUN_SIZES: IntArray = intArrayOf(256, 1024, 4096, 16 * 1024)
        const val SMALL_RUNS_PER_SLAB: Int = 16
        private const val SMALL_IDLE_CAP_BYTES: Int = 1024 * 1024
        private const val SMALL_ALIGN: Long = 64L

        /** The class above one run: 128 KiB runs, 8 to a slab, at most 16 idle (2 MiB). */
        const val LARGE_RUN_SIZE: Int = 128 * 1024
        private const val LARGE_RUNS_PER_SLAB: Int = 8
        private const val LARGE_IDLE_CAP_RUNS: Int = 16
        private const val RUN_BITS = 4
        private const val RUN_MASK = (1 shl RUN_BITS) - 1
        private const val INITIAL_TABLE = 16

        private const val NO_RUN = -1
        private const val LOW_32_BITS = 0xFFFF_FFFFL
        private const val EMPTY_HEAD: Long = NO_RUN.toLong() and LOW_32_BITS

        private fun packHead(
            stamp: Int,
            top: Int,
        ): Long = (stamp.toLong() shl Int.SIZE_BITS) or (top.toLong() and LOW_32_BITS)

        private fun stampOf(head: Long): Int = (head ushr Int.SIZE_BITS).toInt()

        private fun topOf(head: Long): Int = head.toInt()

        private val instance = AtomicReference<IoBufferPool?>(null)

        /** The one io pool, made on first use. */
        val shared: IoBufferPool
            get() {
                instance.load()?.let { return it }
                val made = IoBufferPool(watchMemoryPressure = true)
                return if (instance.compareAndSet(null, made)) made else instance.load()!!
            }

        /** The io pool if anything has asked for it yet, else null: a memory-pressure callback must not make one. */
        fun existing(): IoBufferPool? = instance.load()
    }
}

/**
 * One 64 KiB run: a view onto its slab, handed out and taken back as itself (no wrapper per take). While it is in the pool it is
 * refused, like a handle; once it is out again, an old reference to it reads the new owner's bytes, as [RawPoolApi] says of a raw buffer.
 */
@OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)
internal class IoRun(
    view: PlatformBuffer,
    val slab: IoSlab,
    val pool: IoBufferPool,
    private val k: Int,
    runSize: Int,
) : CheckedBuffer(view, Lender.Itself, FIRST_TURN) {
    /** The run's id in the free stack: its slab's table index and its place in the slab. */
    val id: Int get() = (slab.index shl 4) or k

    /** Where the run starts in its slab. */
    val slabOffset: Int = k * runSize

    /** The link to the run below this one on the free stack. Written before the CAS that publishes the run. */
    var next: Int = -1

    /** 1 while out of the pool; kept only while the raw-release checks are on. */
    val out = AtomicInt(0)

    init {
        end() // born in the pool
    }

    /** A caller has it from here on. Plain writes: the free stack's compare-and-set hands them to the next owner. */
    fun taken() = begin()

    /** The pool has it: refused until it is [taken]. */
    fun givenBack() = end()

    override fun refuse(): Nothing = throw IllegalStateException("io run used while it is in the pool")

    /** The run itself, not its bytes: the pool and a transport keep runs in sets while they are idle too. */
    override fun equals(other: Any?): Boolean = this === other

    override fun hashCode(): Int = id

    /** A plain view, for the run's owner: it is not refused when the run goes back. What is lent to others is a [RunView]. */
    override fun slice(byteOrder: ByteOrder): PlatformBuffer = live().slice(byteOrder)

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer = live().slice(offset, length, byteOrder)

    override fun freeNativeMemory(): Unit =
        throw IllegalStateException("an io run goes back with BufferPool.release or releaseRaw, not freeNativeMemory()")
}

/** One 1 MiB native allocation and the state the pool tracks for it. */
@OptIn(ExperimentalAtomicApi::class)
internal class IoSlab(
    val backing: PlatformBuffer,
    val address: Long,
    val size: Int,
) {
    /** The table slot; set before the slab is published and fixed until it is freed. */
    var index: Int = -1

    lateinit var runs: Array<IoRun>

    val state = AtomicInt(LIVE)

    /** What a hook sees of this slab; made once, so walking a run's slab allocates nothing. */
    @OptIn(SlabHookApi::class)
    val view: Slab = Slab(this)

    /** The hook that has been told this slab exists. */
    val announcedTo = AtomicReference<SlabHook?>(null)
}

internal const val LIVE = 0
internal const val RETIRING = 1
internal const val FREED = 2
