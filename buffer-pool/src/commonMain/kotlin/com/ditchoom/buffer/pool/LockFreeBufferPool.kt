package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.bytes
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * Thread-safe buffer pool using lock-free algorithms (stamped stacks over preallocated slots).
 *
 * Uses Compare-And-Swap (CAS) operations for thread-safe access without locks, and caches and
 * hands out buffers without allocating ([BufferSlots]).
 * Suitable for concurrent access from multiple threads/coroutines.
 *
 * Allocations are rounded up to size classes (power-of-two up to 1 MiB, 1 MiB
 * multiples above) and cached buffers are
 * bucketed by class — one stack per class ([BufferSizeClass]) — so mixed-size
 * churn neither allocates unique odd sizes (which fragment freelist allocators,
 * catastrophically on Android/ART — see ANDROID_ART_ALLOCATOR.md) nor
 * frees-and-reallocates on wrong-sized pops.
 *
 * For single-threaded use, prefer [SingleThreadedBufferPool] for better performance.
 *
 * Uses `kotlin.concurrent.atomics` (stdlib) rather than the atomicfu plugin so the
 * bytecode is portable to Android without a build-time transform step — the atomicfu
 * transform didn't run for the `-android` variant, leaving `kotlinx.atomicfu.AtomicFU`
 * referenced at runtime with no declared dependency (NoClassDefFoundError). Mirrors
 * [com.ditchoom.buffer.codec.GrowableWriteBufferPool].
 */
@OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)
internal class LockFreeBufferPool(
    maxPoolSize: Int,
    private val defaultBufferSize: Int,
    private val factory: BufferFactory,
) : BufferPool {
    override val threadingMode: ThreadingMode get() = ThreadingMode.MultiThreaded

    override val allocatesNativeMemory: Boolean get() = factory.allocatesNativeMemory

    // One slot per cached buffer, so the slot count is the cap. A buffer lives in the bucket of
    // its capacity's floor log2, so every buffer in bucket k has capacity >= 1 shl k.
    private val slots = BufferSlots(maxPoolSize.coerceAtLeast(0), BufferSizeClass.BUCKET_COUNT)

    // Atomic statistics. Every acquire counts exactly one hit or miss, so their sum is the total.
    private val poolHits = AtomicLong(0L)
    private val poolMisses = AtomicLong(0L)

    override fun allocate(
        size: ByteCount,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        val requested = size.toIntOrThrow()
        val buffer = acquire(size)
        if (buffer is PlatformBuffer && buffer.byteOrder == byteOrder) return buffer
        release(buffer)
        return allocateOrReclaim {
            factory.allocate(BufferSizeClass.roundUp(maxOf(requested, defaultBufferSize)).bytes, byteOrder)
        }
    }

    override fun wrap(
        array: ByteArray,
        byteOrder: ByteOrder,
    ): PlatformBuffer = factory.wrap(array, byteOrder)

    private val lender = PoolLender(this)

    // One value per handout, so two handouts of the same storage never share a generation (until it wraps).
    private val generations = AtomicInt(0)

    override fun acquire(minSize: ByteCount): ReadWriteBuffer =
        PooledBuffer(takeUnwrapped(minSize.toIntOrThrow()), lender, generations.fetchAndAdd(1) + 1)

    // Raw buffers out of this pool, counted only while the raw-release checks are on.
    private val rawOut = AtomicInt(0)

    @RawPoolApi
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    override fun acquireRaw(minSize: ByteCount): PlatformBuffer {
        val buffer = takeUnwrapped(minSize.toIntOrThrow())
        if (rawPoolChecks) {
            val _ = rawOut.fetchAndAdd(1)
        }
        return buffer
    }

    @RawPoolApi
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    override fun releaseRaw(buffer: PlatformBuffer) {
        if (buffer is PooledBuffer || buffer is IoRun) throw RawReleaseException.PooledHandle()
        if (buffer is CheckedBuffer) throw RawReleaseException.LentView()
        val bucket = BufferSizeClass.bucketForCapacity(buffer.capacity)
        if (rawPoolChecks) {
            if (slots.holds(bucket, buffer)) throw RawReleaseException.AlreadyCached()
            if (rawOut.fetchAndAdd(-1) <= 0) {
                val _ = rawOut.fetchAndAdd(1)
                throw RawReleaseException.MoreReleasesThanAcquires()
            }
        }
        if (!slots.offer(bucket, buffer)) buffer.freeNativeMemory()
    }

    /** A pooled buffer with no wrapper, for an owner that returns it with [release] exactly once. */
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    internal fun takeUnwrapped(minSize: Int): PlatformBuffer {
        val size = maxOf(minSize, defaultBufferSize)

        // Try to pop a fitting buffer from the size-class stacks (lock-free)
        val buffer = popAtLeast(size) ?: popFromFloorBucket(size)

        val raw =
            if (buffer != null && buffer.capacity >= size) {
                val _ = poolHits.fetchAndAdd(1L)
                buffer.resetForWrite()
                buffer
            } else {
                val _ = poolMisses.fetchAndAdd(1L)
                // Only reachable via bucket 0's zero-capacity edge case; free the popped
                // buffer's native memory before allocating fresh, otherwise it leaks
                // (Arena.ofShared never closes, FfmAutoBuffer waits on GC).
                buffer?.freeNativeMemory()
                allocateOrReclaim { factory.allocate(BufferSizeClass.roundUp(size).bytes) }
            }
        return raw
    }

    override fun release(buffer: ReadWriteBuffer) {
        val raw =
            when (buffer) {
                is PooledBuffer ->
                    when {
                        buffer.pool === this -> buffer.takeBack() ?: return
                        // Defensive backstop for nested pools (BufferPool.invoke collapses these, so
                        // this only fires if one is built directly via the internal constructor): a
                        // buffer whose owner is THIS pool's own backing factory legitimately belongs to
                        // that inner pool — route it back there instead of crashing. Genuine misuse
                        // (an unrelated pool) still throws below.
                        buffer.pool === factory -> {
                            buffer.freeNativeMemory()
                            return
                        }
                        else ->
                            throw IllegalArgumentException(
                                "Cannot release a buffer to a different pool than the one it was acquired from",
                            )
                    }
                is TrackedSlice -> return buffer.releaseToPool()
                is IoRun ->
                    throw IllegalArgumentException(
                        "Cannot release a buffer to a different pool than the one it was acquired from",
                    )
                is CheckedBuffer -> throw RawReleaseException.LentView()
                is PlatformBuffer -> buffer
                else -> return
            }

        if (!slots.offer(BufferSizeClass.bucketForCapacity(raw.capacity), raw)) raw.freeNativeMemory()
    }

    override fun stats(): PoolStats {
        val hits = poolHits.load()
        val misses = poolMisses.load()
        return PoolStats(
            totalAllocations = hits + misses,
            poolHits = hits,
            poolMisses = misses,
            currentPoolSize = slots.cachedCount(),
            peakPoolSize = slots.peakCount(),
        )
    }

    override fun trim(keep: ByteCount) {
        // Pop from the largest class down and free each buffer, restarting the scan every time:
        // freeNativeMemory() could re-enter release() and push onto any bucket, including one already drained.
        var idle = slots.cachedBytes()
        val limit = keep.inWholeBytes
        while (idle > limit) {
            val buffer = popLargest() ?: break
            idle -= buffer.capacity
            buffer.freeNativeMemory()
        }
    }

    /**
     * Pops a cached buffer guaranteed to hold [size] bytes, searching the request's own
     * size class first and falling back to larger classes. Returns null on miss.
     */
    private fun popAtLeast(size: Int): PlatformBuffer? {
        for (bucket in BufferSizeClass.bucketForRequest(size) until BufferSizeClass.BUCKET_COUNT) {
            val buffer = slots.take(bucket)
            if (buffer != null) return buffer
        }
        return null
    }

    /**
     * A class above 16 MiB is filed one bucket below the one its own request searches first, so a miss there
     * tries that bucket too. Off the hit path: the common acquire never reaches it.
     */
    private fun popFromFloorBucket(size: Int): PlatformBuffer? {
        val floor = BufferSizeClass.floorBucketForRequest(size)
        if (floor < 0) return null
        val candidate = slots.take(floor) ?: return null
        if (candidate.capacity >= size) return candidate
        // Smaller than this request: it stays cached for the requests it does fit.
        if (!slots.offer(floor, candidate)) candidate.freeNativeMemory()
        return null
    }

    /** Pops from the largest non-empty bucket. Used by [trim]. */
    private fun popLargest(): PlatformBuffer? {
        for (bucket in BufferSizeClass.BUCKET_COUNT - 1 downTo 0) {
            val buffer = slots.take(bucket)
            if (buffer != null) return buffer
        }
        return null
    }
}
