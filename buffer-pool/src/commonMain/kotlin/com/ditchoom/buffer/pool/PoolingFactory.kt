package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.PlatformBuffer


/**
 * Returns a factory that acquires buffers from the given [pool] instead of
 * allocating new ones. The returned buffers are [PooledBuffer][com.ditchoom.buffer.pool.PooledBuffer]
 * instances whose [freeNativeMemory][PlatformBuffer.freeNativeMemory] returns them to the pool.
 *
 * ```kotlin
 * val pool = BufferPool()
 * val factory = BufferFactory.Default.withPooling(pool)
 * val buf = factory.allocate(1024.bytes) // acquired from pool
 * buf.freeNativeMemory()           // returned to pool
 * ```
 */
fun BufferFactory.withPooling(pool: BufferPool): BufferFactory = PoolingFactory(this, pool)

internal class PoolingFactory(
    private val delegate: BufferFactory,
    private val pool: BufferPool,
) : BufferFactory {
    override fun allocate(
        size: ByteCount,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        val buffer = pool.acquire(size)
        // Apply the delegate's per-buffer decoration to the pool-borrowed buffer. For a plain
        // delegate this is identity; for a wrapping delegate like secure() it returns e.g.
        // SecureBuffer(zeroInit(pooled)) so freeNativeMemory() wipes the buffer *then* returns
        // it to the pool. This makes secure().withPooling(pool) wipe correctly — the secure
        // layer no longer has to be the outermost factory.
        if (buffer is PlatformBuffer && buffer.byteOrder == byteOrder) return delegate.decorate(buffer)
        // Byte order mismatch or not a PlatformBuffer — release back and allocate fresh.
        // delegate.allocate already applies the delegate's decoration (e.g. secure-wraps),
        // so this fallback path is decorated too; just not pooled.
        pool.release(buffer)
        return delegate.allocate(size, byteOrder)
    }

    override fun wrap(
        array: ByteArray,
        byteOrder: ByteOrder,
    ): PlatformBuffer = delegate.wrap(array, byteOrder)

    // A pool cannot pool an externally-owned buffer, so decoration is the delegate's only
    // contribution here — forward it. (PoolingFactory itself adds no per-buffer wrapper.)
    override fun decorate(buffer: PlatformBuffer): PlatformBuffer = delegate.decorate(buffer)

    // Buffers come from the pool (or, on a mismatch, from the delegate): native only if both are.
    override val allocatesNativeMemory: Boolean get() = pool.allocatesNativeMemory && delegate.allocatesNativeMemory
}
