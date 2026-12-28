package com.ditchoom.buffer

import com.ditchoom.buffer.pool.LockFreeBufferPool
import com.ditchoom.buffer.pool.PooledBuffer
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

/**
 * Model checks [LockFreeBufferPool]'s acquire and release: a cached buffer is handed to one holder
 * at a time, and every buffer the factory made is held, cached or freed — never lost, never twice.
 *
 * Sizes 64 and 1024 land in different size classes, and the cap of 2 forces slot reuse, so the
 * interleavings cover a slot moving between buckets while another thread is mid-acquire.
 *
 * Slot reuse and its ABA hazard are model checked one level down, where a corrupted stack is
 * observable directly: [BufferSlotsLincheckTest].
 */
@Param(name = "size", gen = IntGen::class, conf = "0:1")
class LockFreeBufferPoolLincheckTest {
    private val factory = CountingFactory(BufferFactory.managed())
    private val pool = LockFreeBufferPool(maxPoolSize = 2, defaultBufferSize = 1, factory = factory)
    private val held = ConcurrentLinkedDeque<PooledBuffer>()
    private val sharedHandOuts = AtomicInteger()

    @Operation
    fun acquire(
        @Param(name = "size") sizeClass: Int,
    ) {
        val buffer = pool.acquire(if (sizeClass == 0) 64 else 1024) as PooledBuffer
        if ((buffer.inner as CountingBuffer).holders.incrementAndGet() != 1) sharedHandOuts.incrementAndGet()
        held.add(buffer)
    }

    /** Releases the most recently acquired buffer still held. */
    @Operation
    fun releaseOne() {
        val buffer = held.pollLast() ?: return
        (buffer.inner as CountingBuffer).holders.decrementAndGet()
        buffer.freeNativeMemory()
    }

    @Validate
    fun everyBufferIsHeldCachedOrFreedExactlyOnce() {
        check(sharedHandOuts.get() == 0) { "${sharedHandOuts.get()} acquire(s) got a buffer another holder still held" }
        val cached = pool.stats().currentPoolSize
        check(cached in 0..2) { "the pool reports $cached cached buffers with a cap of 2" }
        val made = factory.made.get()
        val freed = factory.freed.get()
        check(made == held.size + cached + freed) {
            "the factory made $made buffers: ${held.size} held + $cached cached + $freed freed"
        }
    }

    @Test
    fun acquireAndReleaseNeverShareOrLoseABuffer() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(3)
            .actorsBefore(2)
            .actorsAfter(1)
            .iterations(100)
            .invocationsPerIteration(5_000)
            .check(this::class)
    }

    private class CountingBuffer(
        private val inner: PlatformBuffer,
        private val freed: AtomicInteger,
    ) : PlatformBuffer by inner {
        val holders = AtomicInteger()

        override fun freeNativeMemory() {
            freed.incrementAndGet()
            inner.freeNativeMemory()
        }
    }

    private class CountingFactory(
        private val delegate: BufferFactory,
    ) : BufferFactory {
        val made = AtomicInteger()
        val freed = AtomicInteger()

        override fun allocate(
            size: Int,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            made.incrementAndGet()
            return CountingBuffer(delegate.allocate(size, byteOrder), freed)
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = delegate.wrap(array, byteOrder)
    }
}
