package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.bytes

/**
 * Fast buffer pool implementation optimized for single-threaded access.
 *
 * NOT thread-safe. Use when pool is confined to a single coroutine/thread.
 * For multi-threaded access, use [LockFreeBufferPool] instead.
 *
 * Allocations are rounded up to size classes (power-of-two up to 1 MiB, 1 MiB
 * multiples above) and cached buffers are
 * bucketed by class ([BufferSizeClass]), so mixed-size churn neither allocates unique
 * odd sizes (which fragment freelist allocators, catastrophically on Android/ART — see
 * ANDROID_ART_ALLOCATOR.md) nor frees-and-reallocates on wrong-sized pops.
 */
@OptIn(InternalBufferApi::class)
internal class SingleThreadedBufferPool(
    private val maxPoolSize: Int,
    private val defaultBufferSize: Int,
    private val factory: BufferFactory,
) : BufferPool {
    override val threadingMode: ThreadingMode get() = ThreadingMode.SingleThreaded

    override val allocatesNativeMemory: Boolean get() = factory.allocatesNativeMemory

    // One deque per size class; a buffer lives in the bucket of its capacity's floor
    // log2, so every buffer in bucket k has capacity >= 1 shl k.
    private val buckets = Array(BufferSizeClass.BUCKET_COUNT) { ArrayDeque<PlatformBuffer>() }
    private var pooledCount = 0

    private var totalAllocations = 0L
    private var poolHits = 0L
    private var poolMisses = 0L
    private var peakPoolSize = 0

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
    private var generations = 0

    override fun acquire(minSize: ByteCount): ReadWriteBuffer {
        val raw = takeUnwrapped(minSize)
        return PooledBuffer(raw, lender, ++generations)
    }

    // Raw buffers out of this pool, counted only while the raw-release checks are on.
    private var rawOut = 0

    @RawPoolApi
    override fun acquireRaw(minSize: ByteCount): PlatformBuffer {
        val buffer = takeUnwrapped(minSize)
        if (rawPoolChecks) rawOut++
        return buffer
    }

    @RawPoolApi
    override fun releaseRaw(buffer: PlatformBuffer) {
        if (buffer is PooledBuffer || buffer is IoRun) throw RawReleaseException.PooledHandle()
        if (buffer is CheckedBuffer) throw RawReleaseException.LentView()
        if (rawPoolChecks) {
            // Indexed, not any {}: an iterator would allocate on the path the checks must keep at 0 B.
            val cached = buckets[BufferSizeClass.bucketForCapacity(buffer.capacity)]
            for (i in cached.indices) if (cached[i] === buffer) throw RawReleaseException.AlreadyCached()
            if (rawOut <= 0) throw RawReleaseException.MoreReleasesThanAcquires()
            rawOut--
        }
        release(buffer)
    }

    /**
     * A pooled buffer with no wrapper, for an owner that returns it with [release] exactly once. The hit path compares the
     * request as a `Long` against the default size; only a request above it is range-checked.
     */
    internal fun takeUnwrapped(minSize: ByteCount): PlatformBuffer =
        takeSized(if (minSize.inWholeBytes <= defaultBufferSize) defaultBufferSize else minSize.toIntOrThrow())

    internal fun takeUnwrapped(minSize: Int): PlatformBuffer = takeSized(maxOf(minSize, defaultBufferSize))

    private inline fun takeSized(size: Int): PlatformBuffer {
        totalAllocations++

        val buffer = popAtLeast(size) ?: popFromFloorBucket(size)

        val raw =
            if (buffer != null && buffer.capacity >= size) {
                poolHits++
                buffer.resetForWrite()
                buffer
            } else {
                poolMisses++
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

        if (pooledCount < maxPoolSize) {
            buckets[BufferSizeClass.bucketForCapacity(raw.capacity)].addLast(raw)
            pooledCount++
            if (pooledCount > peakPoolSize) {
                peakPoolSize = pooledCount
            }
        } else {
            raw.freeNativeMemory()
        }
    }

    override fun stats(): PoolStats =
        PoolStats(
            totalAllocations = totalAllocations,
            poolHits = poolHits,
            poolMisses = poolMisses,
            currentPoolSize = pooledCount,
            peakPoolSize = peakPoolSize,
        )

    override fun trim(keep: ByteCount) {
        // Drain-and-free, largest class first: remove each buffer before freeing it, restarting the bucket
        // scan every iteration. freeNativeMemory() could re-enter release() (via PooledBuffer.releaseRef)
        // and modify any deque, so neither an iterator nor a cached per-bucket loop is safe.
        var idle = 0L
        for (deque in buckets) for (i in deque.indices) idle += deque[i].capacity
        val limit = keep.inWholeBytes
        while (idle > limit) {
            val deque = buckets.lastOrNull { it.isNotEmpty() } ?: break
            pooledCount--
            val buffer = deque.removeFirst()
            idle -= buffer.capacity
            buffer.freeNativeMemory()
        }
    }

    /**
     * Removes and returns a cached buffer guaranteed to hold [size] bytes, searching the
     * request's own size class first and falling back to larger classes, or null.
     */
    private fun popAtLeast(size: Int): PlatformBuffer? {
        for (bucket in BufferSizeClass.bucketForRequest(size) until BufferSizeClass.BUCKET_COUNT) {
            val buffer = buckets[bucket].removeLastOrNull()
            if (buffer != null) {
                pooledCount--
                return buffer
            }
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
        val candidate = buckets[floor].lastOrNull()
        if (candidate == null || candidate.capacity < size) return null
        buckets[floor].removeLast()
        pooledCount--
        return candidate
    }
}
