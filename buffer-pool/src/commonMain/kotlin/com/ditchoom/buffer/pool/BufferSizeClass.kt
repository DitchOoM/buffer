package com.ditchoom.buffer.pool

/**
 * Power-of-two size classes for pooled buffer allocations.
 *
 * Pools round every allocation up to a size class and index their cached buffers by
 * class, for two reasons:
 * - **Allocator fragmentation:** exact odd-sized allocations (e.g. an assembled
 *   8 MiB + 29 network message) produce unique block sizes that freelist allocators
 *   cannot coalesce or reuse. On Android/ART this permanently fragments the Large
 *   Object Space and the non-moving malloc space until MB-scale allocations fail with
 *   tens of MB free (see ANDROID_ART_ALLOCATOR.md). Rounding keeps live block sizes
 *   commensurable: power-of-two classes up to 1 MiB, 1 MiB multiples above (capping
 *   round-up waste at 1 MiB instead of doubling large allocations).
 * - **Size-aware reuse:** bucketing by class lets acquire() pop a buffer that is
 *   guaranteed to fit instead of freeing and reallocating on a wrong-sized pop.
 *
 * Invariant: a buffer stored in bucket `b` has `capacity >= classSize(b)`, and a request routed to
 * bucket `b` needs at most `classSize(b)` bytes, so any buffer found in bucket `b` or higher satisfies
 * the request (see [BUCKET_COUNT] for the class layout). The single exception is bucket 0, which also
 * holds zero-capacity buffers; acquire() keeps a defensive capacity check.
 */
internal object BufferSizeClass {
    /** Largest power-of-two size representable as a positive Int (2^30 = 1 GiB). */
    private const val MAX_POW2: Int = 1 shl 30

    /**
     * Above this size, rounding switches from next-power-of-two to next-multiple-of-this.
     * Power-of-two rounding wastes up to 100% (a 16 MiB + 29 request would allocate
     * 32 MiB), which doubles peak memory for large-message workloads — enough to tip
     * heap-constrained Android over the edge (Autobahn 9.1.6 echoes a 16 MB message on
     * a 576 MB-cap device). Multiples of a 1 MiB quantum keep every large block size
     * commensurable — freelist allocators can coalesce and re-split them freely, which
     * is what actually prevents fragmentation — while capping waste at 1 MiB.
     */
    private const val LARGE_GRANULARITY: Int = 1 shl 20

    private const val MIB_SHIFT: Int = 20

    /** Bucket of the 1 MiB class: the last of the power-of-two buckets (2^0 .. 2^20). */
    private const val ONE_MIB_BUCKET: Int = MIB_SHIFT

    /**
     * Above 1 MiB, every class up to this many MiB has a bucket of its own, because that is the range where
     * sizes the pool allocates are 1 MiB multiples that are not powers of two (3, 5, 6, 7, 9 ... MiB). With
     * one bucket per power-of-two exponent such a buffer would be filed below the bucket its own size
     * class searches, and exact same-size churn would miss the pool on every acquire.
     */
    private const val FINE_MAX_MIB: Int = 16

    /** Requests above this many bytes may be filed one bucket below where they search first: see [floorBucketForRequest]. */
    const val FINE_LIMIT_BYTES: Int = FINE_MAX_MIB shl MIB_SHIFT

    /** Fine buckets: class m MiB (2 <= m <= [FINE_MAX_MIB]) is bucket `FINE_BASE + m`. */
    private const val FINE_BASE: Int = ONE_MIB_BUCKET - 1

    /** First coarse bucket: capacities of 2^[COARSE_FIRST_EXP] and up, one bucket per power of two. */
    private const val COARSE_FIRST_EXP: Int = 25

    private const val COARSE_BASE: Int = FINE_BASE + FINE_MAX_MIB + 1

    /**
     * Buckets: 0..20 are 2^0..2^20 bytes, 21..35 are 2..16 MiB in 1 MiB steps, 36..41 are 2^25..2^30 bytes.
     * Bucket `b` holds buffers of at least its class size, and a request routed to `b` needs at most that,
     * so any buffer found in `b` or higher satisfies it.
     */
    const val BUCKET_COUNT: Int = COARSE_BASE + (30 - COARSE_FIRST_EXP) + 1

    /**
     * Rounds [size] up to its size class: the next power of two up to [LARGE_GRANULARITY],
     * the next [LARGE_GRANULARITY] multiple up to [MAX_POW2], or the exact size above
     * [MAX_POW2] (where rounding could overflow Int).
     *
     * Requests above [MAX_POW2] route to no bucket: they always miss and allocate exactly, and are
     * (deliberately) never served from the pool. Their released buffers land in the top bucket and remain
     * reusable for any request up to [MAX_POW2].
     *
     * Same-size churn is served from the pool for every class up to [FINE_MAX_MIB] MiB (each has its own
     * bucket) and for powers of two above it. A non-power-of-two class above that is filed under the bucket
     * below the one its own request searches first, so the pools also try that bucket ([floorBucketForRequest]).
     */
    fun roundUp(size: Int): Int =
        when {
            size <= 1 -> size.coerceAtLeast(0)
            size > MAX_POW2 -> size
            size > LARGE_GRANULARITY ->
                (size + LARGE_GRANULARITY - 1) and (LARGE_GRANULARITY - 1).inv()
            else -> 1 shl ceilLog2(size)
        }

    private fun ceilLog2(size: Int): Int = Int.SIZE_BITS - (size - 1).countLeadingZeroBits()

    /**
     * Index of the smallest bucket whose buffers are guaranteed to satisfy [size], or [BUCKET_COUNT] (no
     * bucket: always a miss) for a request above [MAX_POW2].
     */
    fun bucketForRequest(size: Int): Int =
        when {
            size <= 1 -> 0
            size > MAX_POW2 -> BUCKET_COUNT
            size <= LARGE_GRANULARITY -> ceilLog2(size)
            size <= FINE_MAX_MIB shl MIB_SHIFT -> FINE_BASE + ((size + LARGE_GRANULARITY - 1) ushr MIB_SHIFT)
            else -> COARSE_BASE + (ceilLog2(size) - COARSE_FIRST_EXP)
        }

    /**
     * The bucket below [bucketForRequest] where a buffer allocated for [size] is filed, or -1 when it is filed
     * at or above the bucket searched first (every size up to [FINE_MAX_MIB] MiB, and powers of two above it).
     *
     * Above [FINE_MAX_MIB] MiB the buckets are one per power of two but the classes are 1 MiB multiples, so a
     * 20 MiB buffer is filed under the 16 MiB bucket while its own request starts at the 32 MiB one. That
     * bucket holds capacities from 16 MiB up to just below 32 MiB, so a buffer popped from it is checked
     * against [size] and put back when it is too small. Requests above 1 GiB are never served from the pool.
     */
    fun floorBucketForRequest(size: Int): Int {
        if (size <= FINE_LIMIT_BYTES || size > MAX_POW2) return -1
        val floor = bucketForCapacity(roundUp(size))
        return if (floor < bucketForRequest(size)) floor else -1
    }

    /** Index of the bucket a buffer of [capacity] is stored in: its largest class that it satisfies. */
    fun bucketForCapacity(capacity: Int): Int =
        when {
            capacity <= 1 -> 0
            capacity < LARGE_GRANULARITY -> (Int.SIZE_BITS - 1) - capacity.countLeadingZeroBits()
            capacity < 2 * LARGE_GRANULARITY -> ONE_MIB_BUCKET
            capacity < (1 shl COARSE_FIRST_EXP) ->
                FINE_BASE + minOf(capacity ushr MIB_SHIFT, FINE_MAX_MIB)
            else -> COARSE_BASE + ((Int.SIZE_BITS - 1) - capacity.countLeadingZeroBits() - COARSE_FIRST_EXP)
        }
}
