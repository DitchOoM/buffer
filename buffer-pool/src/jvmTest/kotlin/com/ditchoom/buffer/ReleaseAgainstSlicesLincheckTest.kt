package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.IoBufferPool
import com.ditchoom.buffer.pool.PooledBuffer
import com.ditchoom.buffer.pool.ThreadingMode
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

/**
 * [BufferPool.release] of a handle against everything a slice of it can do at the same time: be taken, be cut again, be freed, be
 * released. Whatever the order, the memory goes back once, and from the moment somebody else has it nothing taken from the handle
 * before reads it. One model for each way a pool gives memory back: into its stacks, to the io pool's free runs, and to the system.
 */
abstract class ReleaseAgainstSlicesModel(
    private val pool: BufferPool,
    size: Int,
) {
    private val size = size.bytes
    private val chunk = pool.acquire(this.size) as PooledBuffer
    private val memory = chunk.inner
    private val first: PlatformBuffer = chunk.slice()

    /** Every slice ever taken: what was given back stays here, so its refusal is looked at too. */
    private val slices = ConcurrentLinkedQueue<PlatformBuffer>().apply { add(first) }

    /** Whoever takes memory keeps it, so none may be seen here twice. Compared by identity: two empty buffers are equal. */
    private val taken = ConcurrentLinkedQueue<PlatformBuffer>()

    @Operation
    fun release() = pool.release(chunk)

    @Operation
    fun takeSlice(): String = keep { chunk.slice() }

    @Operation
    fun sliceOfTheSlice(): String = keep { first.slice(0, 1) }

    @Operation
    fun freeTheSlice() = first.freeNativeMemory()

    @Operation
    fun releaseTheSlice() = pool.release(first)

    @Operation
    fun lend() {
        val next = (pool.acquire(size) as PooledBuffer).inner
        taken.add(next)
        check(taken.count { it === next } == 1) { "the same memory was lent twice" }
    }

    private fun keep(take: () -> PlatformBuffer): String =
        try {
            slices.add(take())
            "ok"
        } catch (_: IllegalStateException) {
            "refused"
        }

    @Validate
    fun nothingFromBeforeReadsMemorySomebodyElseHas() {
        if (!gone(taken.any { it === memory })) return
        check(refuses(chunk)) { "the memory has a new owner and the released handle reads it" }
        check(slices.all(::refuses)) { "the memory has a new owner and a slice from before reads it" }
    }

    /** Whether the memory has left the handle: it was [lent], or (a pool that keeps nothing) freed. */
    protected open fun gone(lent: Boolean): Boolean = lent

    private fun refuses(buffer: PlatformBuffer): Boolean =
        try {
            buffer[0]
            false
        } catch (_: IllegalStateException) {
            true
        }

    @Test
    fun aSliceNeverOutlivesTheRelease() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(2)
            .actorsBefore(0)
            .actorsAfter(1)
            .iterations(60)
            .invocationsPerIteration(2_000)
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::release)
                        actor(::lend)
                    }
                    thread { actor(::takeSlice) }
                }
                post { actor(::lend) }
            }.addCustomScenario {
                parallel {
                    thread {
                        actor(::release)
                        actor(::lend)
                    }
                    thread {
                        actor(::freeTheSlice)
                        actor(::lend)
                    }
                }
            }.addCustomScenario {
                parallel {
                    thread {
                        actor(::release)
                        actor(::lend)
                    }
                    thread {
                        actor(::sliceOfTheSlice)
                        actor(::releaseTheSlice)
                    }
                }
                post { actor(::lend) }
            }.check(this::class)
    }
}

class ReleaseAgainstSlicesLincheckTest :
    ReleaseAgainstSlicesModel(
        BufferPool(ThreadingMode.MultiThreaded, maxPoolSize = 4, defaultBufferSize = 64.bytes, factory = BufferFactory.managed()),
        size = 64,
    )

/** The io pool: a run goes back to a free stack, and the slab it is from may be freed by the release. */
class ReleaseAgainstSlicesOnTheIoPoolLincheckTest :
    ReleaseAgainstSlicesModel(
        IoBufferPool(
            runSize = 2048,
            runsPerSlab = 2,
            idleCapRuns = 2,
            slabFactory = BufferFactory.managed(),
            stripes = 1,
            stripeHint = { 0 },
            smallRunSizes = IntArray(0),
        ),
        size = 2048,
    )

/** A full pool: the release frees the memory, once, and a slice of it is refused from then on. */
class ReleaseAgainstSlicesOnAFullPoolLincheckTest private constructor(
    private val factory: CountingFactory,
) : ReleaseAgainstSlicesModel(
        BufferPool(ThreadingMode.MultiThreaded, maxPoolSize = 0, defaultBufferSize = 64.bytes, factory = factory),
        size = 64,
    ) {
    constructor() : this(CountingFactory())

    override fun gone(lent: Boolean): Boolean {
        val freed = factory.freedFirst.get()
        check(freed <= 1) { "the memory was freed $freed times" }
        return freed == 1
    }

    internal class CountingFactory : BufferFactory {
        private val made = AtomicInteger()

        /** How often the first buffer, the handle's, was freed. */
        val freedFirst = AtomicInteger()

        override val allocatesNativeMemory: Boolean get() = false

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            val inner = BufferFactory.managed().allocate(size, byteOrder)
            if (made.getAndIncrement() > 0) return inner
            return object : PlatformBuffer by inner {
                override fun freeNativeMemory() {
                    freedFirst.incrementAndGet()
                }
            }
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = BufferFactory.managed().wrap(array, byteOrder)
    }
}
