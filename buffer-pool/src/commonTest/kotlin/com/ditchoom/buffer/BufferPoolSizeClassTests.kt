package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.BufferSizeClass
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.counting
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Size classes above 1 MiB: same-size churn is served from the pool, and no bucket ever holds a buffer too small for a request routed to it. */
class BufferPoolSizeClassTests {
    private val mib = 1 shl 20

    /**
     * Buffers of any [capacity] over 16 bytes of memory. The pool files a buffer by its capacity alone, so that is all a test of the size classes
     * above 16 MiB needs, and it runs where no array of 48 MiB is to be had (an Android app's heap may end at 192 MiB, in pieces).
     */
    private object InNameOnly : BufferFactory by BufferFactory.managed() {
        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = Named(BufferFactory.managed().allocate(16.bytes, byteOrder), size.toIntOrThrow())

        private class Named(
            inner: PlatformBuffer,
            override val capacity: Int,
        ) : PlatformBuffer by inner {
            private var limit = capacity

            override fun limit() = limit

            override fun setLimit(limit: Int) {
                this.limit = limit
            }

            override fun resetForWrite() {
                position(0)
                limit = capacity
            }
        }
    }

    @Test
    fun sameSizeChurnAboveOneMiBHitsThePool() {
        for (mode in ThreadingMode.entries) {
            for (size in listOf(
                mib + 1,
                2 * mib + mib / 2,
                3 * mib,
                5 * mib + 17,
                6 * mib,
                7 * mib - 1,
                9 * mib,
                13 * mib + 29,
                15 * mib + 1,
            )) {
                val pool = BufferPool(mode, maxPoolSize = 4, defaultBufferSize = 1024.bytes, factory = BufferFactory.managed())
                repeat(5) {
                    val buffer = pool.acquire(size.bytes)
                    assertTrue(buffer.capacity >= size, "$mode $size: capacity ${buffer.capacity}")
                    pool.release(buffer)
                }
                val stats = pool.stats()
                assertEquals(1L, stats.poolMisses, "$mode $size: only the first acquire allocates")
                assertEquals(4L, stats.poolHits, "$mode $size: the rest are hits")
                pool.trim()
            }
        }
    }

    @Test
    fun sameSizeChurnAboveSixteenMiBAllocatesOnce() {
        for (mode in ThreadingMode.entries) {
            for (size in listOf(17 * mib, 20 * mib, 33_000_000, 33 * mib, 48 * mib)) {
                val counting = InNameOnly.counting()
                val pool = BufferPool(mode, maxPoolSize = 4, defaultBufferSize = 1024.bytes, factory = counting)
                repeat(5) {
                    val buffer = pool.acquire(size.bytes)
                    assertTrue(buffer.capacity >= size, "$mode $size: capacity ${buffer.capacity}")
                    pool.release(buffer)
                }
                assertEquals(1L, counting.allocationCount, "$mode $size: only the first acquire allocates")
                assertEquals(4L, pool.stats().poolHits, "$mode $size: the rest are hits")
                pool.trim()
            }
        }
    }

    @Test
    fun aCachedBufferTooSmallForALargeRequestIsKeptForTheRequestsItFits() {
        for (mode in ThreadingMode.entries) {
            val counting = InNameOnly.counting()
            val pool = BufferPool(mode, maxPoolSize = 4, defaultBufferSize = 1024.bytes, factory = counting)
            pool.release(pool.acquire((17 * mib).bytes))
            val larger = pool.acquire((20 * mib).bytes)
            assertTrue(larger.capacity >= 20 * mib, "$mode: capacity ${larger.capacity}")
            assertEquals(2L, counting.allocationCount, "$mode: the 17 MiB buffer cannot serve 20 MiB")
            pool.release(larger)
            pool.release(pool.acquire((17 * mib).bytes))
            assertEquals(2L, counting.allocationCount, "$mode: both sizes are served from the pool afterwards")
            pool.trim()
        }
    }

    @Test
    fun aLargerCachedBufferServesASmallerRequestOfALargerClass() {
        val pool =
            BufferPool(
                threadingMode = ThreadingMode.MultiThreaded,
                maxPoolSize = 4,
                defaultBufferSize = 1024.bytes,
                factory = BufferFactory.managed(),
            )
        pool.release(pool.acquire((7 * mib).bytes))
        val buffer = pool.acquire((3 * mib + 5).bytes)
        assertEquals(7 * mib, buffer.capacity)
        assertEquals(1L, pool.stats().poolHits)
        pool.release(buffer)
        pool.trim()
    }

    @Test
    fun aBucketNeverHoldsABufferSmallerThanARequestRoutedToIt() {
        val sizes = mutableListOf<Int>()
        for (exp in 0..30) {
            val pow = 1 shl exp
            sizes += listOf(pow - 1, pow, pow + 1, pow + mib / 2, pow + mib + 1)
        }
        for (m in 1..70) sizes += listOf(m * mib - 1, m * mib, m * mib + 1, m * mib + mib / 3)
        for (m in listOf(96, 127, 128, 129, 255, 256, 257, 511, 700, 1000, 1023)) sizes += listOf(m * mib - 1, m * mib, m * mib + 1)
        val valid = sizes.filter { it in 1..(1 shl 30) }.distinct()
        for (capacity in valid) {
            val stored = BufferSizeClass.bucketForCapacity(capacity)
            assertTrue(stored in 0 until BufferSizeClass.BUCKET_COUNT, "capacity $capacity bucket $stored")
            for (request in valid) {
                val routed = BufferSizeClass.bucketForRequest(request)
                if (stored >=
                    routed
                ) {
                    assertTrue(capacity >= request, "capacity $capacity (bucket $stored) found for request $request (bucket $routed)")
                }
            }
        }
        assertEquals(BufferSizeClass.BUCKET_COUNT, BufferSizeClass.bucketForRequest((1 shl 30) + 1))
    }

    @Test
    fun theClassOfARequestIsTheBucketItsOwnBufferIsFiledUnder() {
        // The point of the fine buckets: allocate what roundUp says, and the acquire that asked for it finds it again.
        for (request in listOf(
            1,
            2,
            3,
            1000,
            4096,
            65_537,
            mib,
            mib + 1,
            3 * mib - 1,
            5 * mib + 7,
            16 * mib - 1,
            16 * mib,
            32 * mib,
            64 * mib,
        )) {
            val capacity = BufferSizeClass.roundUp(request)
            assertTrue(
                BufferSizeClass.bucketForCapacity(capacity) >= BufferSizeClass.bucketForRequest(request),
                "request $request rounds to $capacity, filed in ${BufferSizeClass.bucketForCapacity(
                    capacity,
                )}, searched from ${BufferSizeClass.bucketForRequest(request)}",
            )
        }
    }

    @Test
    fun theBucketScanStaysShortEnoughForTheModelChecker() {
        // acquire scans buckets upward and offer scans every bucket's spares, one loop iteration per bucket.
        // Lincheck's model checker reports a loop of more than ~50 iterations as a livelock ("the execution
        // has hung"), which is how 88 buckets turned LockFreeBufferPoolLincheckTest and PooledBufferLincheckTest
        // red with no race behind them. Fewer classes, not a looser checker: raise this only with the checker.
        assertTrue(
            BufferSizeClass.BUCKET_COUNT <= 50,
            "BUCKET_COUNT ${BufferSizeClass.BUCKET_COUNT} makes a bucket scan a livelock to Lincheck",
        )
    }
}
