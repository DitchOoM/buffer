package com.ditchoom.buffer

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Range copies out of one direct base on many threads at once: each copy sees its own range intact, whether it got the base's
 * reusable duplicate or a fresh one because another thread held it, and the base's own position and limit never move.
 */
class RangeDuplicateConcurrencyTest {
    @Test
    fun concurrentRangeCopiesFromOneBaseStayCorrect() {
        val base = BufferFactory.Default.allocate(SIZE.bytes)
        val pool = Executors.newFixedThreadPool(THREADS)
        try {
            for (i in 0 until SIZE) base.writeByte((i * 31).toByte())
            base.position(11)
            val bad = AtomicInteger()
            val ready = CountDownLatch(THREADS)
            val done = CountDownLatch(THREADS)
            for (t in 0 until THREADS) {
                pool.execute {
                    val destination = BufferFactory.Default.allocate(SIZE.bytes)
                    ready.countDown()
                    ready.await()
                    try {
                        repeat(ROUNDS) { round ->
                            val from = (t * 7 + round) % 64
                            val length = 100 + (t * 13 + round) % 800
                            destination.set(5, base, from, length)
                            for (i in 0 until length) if (destination[5 + i] != ((from + i) * 31).toByte()) bad.incrementAndGet()
                        }
                    } finally {
                        destination.freeNativeMemory()
                        done.countDown()
                    }
                }
            }
            assertEquals(true, done.await(60, TimeUnit.SECONDS), "workers finished")
            assertEquals(0, bad.get(), "corrupt bytes seen")
            assertEquals(11, base.position(), "base position unchanged")
            assertEquals(SIZE, base.limit(), "base limit unchanged")
        } finally {
            pool.shutdownNow()
            base.freeNativeMemory()
        }
    }

    private companion object {
        const val SIZE = 1024
        const val THREADS = 8
        const val ROUNDS = 20_000
    }
}
