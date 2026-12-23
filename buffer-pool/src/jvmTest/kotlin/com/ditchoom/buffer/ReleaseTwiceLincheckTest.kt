package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.PooledBuffer
import com.ditchoom.buffer.pool.ThreadingMode
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.test.Test

/**
 * One handle released by two threads, in any mix of [BufferPool.release] and `freeNativeMemory()`, while others take buffers
 * from the pool: its memory is lent at most once more, so a late release never takes it from the one who has it now, and it is
 * lent only when a slice taken before is refused or was given back.
 */
class ReleaseTwiceLincheckTest {
    private val pool =
        BufferPool(
            threadingMode = ThreadingMode.MultiThreaded,
            maxPoolSize = 4,
            defaultBufferSize = 64.bytes,
            factory = BufferFactory.managed(),
        )
    private val chunk = pool.acquire(64.bytes) as PooledBuffer
    private val memory = chunk.inner
    private val slice: PlatformBuffer = chunk.slice()

    /** Whoever takes a buffer keeps it, so no memory may be seen here twice. Compared by identity: two empty buffers are equal. */
    private val taken = ConcurrentLinkedQueue<PlatformBuffer>()

    @Operation
    fun release() = pool.release(chunk)

    @Operation
    fun free() = chunk.freeNativeMemory()

    @Operation
    fun lend() {
        val memory = (pool.acquire(64.bytes) as PooledBuffer).inner
        taken.add(memory)
        check(taken.count { it === memory } == 1) { "the same memory was lent twice" }
    }

    @Validate
    fun memoryASliceStillReadsIsNotLent() {
        val refused =
            try {
                slice[0]
                false
            } catch (_: IllegalStateException) {
                true
            }
        check(refused || taken.none { it === memory }) { "the memory is lent and a slice of the handle before still reads it" }
    }

    @Test
    fun twoReleasesLendTheMemoryOnce() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(2)
            .actorsBefore(0)
            .actorsAfter(1)
            .iterations(60)
            .invocationsPerIteration(3_000)
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::release)
                        actor(::lend)
                    }
                    thread {
                        actor(::release)
                        actor(::lend)
                    }
                }
            }.addCustomScenario {
                parallel {
                    thread {
                        actor(::free)
                        actor(::lend)
                    }
                    thread {
                        actor(::release)
                        actor(::lend)
                    }
                }
            }.check(this::class)
    }
}
