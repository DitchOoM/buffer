package com.ditchoom.buffer

/**
 * Marker interface for buffers that hold resources NOT managed by garbage collection.
 *
 * Buffers implementing this interface **must** be explicitly cleaned up via
 * [PlatformBuffer.freeNativeMemory] or the [use] extension to prevent resource leaks.
 * Buffers that do NOT implement this interface are GC-managed — cleanup is optional.
 *
 * ## Which buffers implement CloseableBuffer?
 *
 * | Platform | Buffer type | Implements CloseableBuffer? |
 * |----------|------------|-----------------------------|
 * | JVM 21+ (default) | FfmAutoBuffer (direct ByteBuffer) | No (GC-managed) |
 * | JVM 21+ (deterministic) | FfmBuffer (Arena.ofShared/ofConfined) | **Yes** (via `BufferFactory.deterministic()`) |
 * | JVM 9-20 (deterministic) | DeterministicDirectJvmBuffer | **Yes** (via `BufferFactory.deterministic()`) |
 * | Android (deterministic) | DeterministicUnsafeJvmBuffer | **Yes** (via `BufferFactory.deterministic()`) |
 * | JVM (default) | DirectJvmBuffer | No (GC fallback) |
 * | Android (deterministic) | DeterministicUnsafeJvmBuffer | **Yes** (via `BufferFactory.deterministic()`) |
 * | Android (default) | DirectJvmBuffer | No (GC-managed) |
 * | Apple | MutableDataBuffer (NSMutableData) | No (ARC-managed) |
 * | Linux (default) | ByteArrayBuffer | No (GC-managed) |
 * | Linux (deterministic) | NativeBuffer (malloc/free) | **Yes** (via `BufferFactory.deterministic()`) |
 * | WASM | LinearBuffer (linear memory) | **Yes** |
 * | JS | JsBuffer (Int8Array) | No (GC-managed) |
 *
 * ## Usage
 *
 * ```kotlin
 * val buffer = BufferFactory.Default.allocate(1024.bytes)
 * if (buffer is CloseableBuffer) {
 *     // Platform requires explicit cleanup
 *     buffer.use { /* ... */ }
 * }
 * // Or always safe — use {} releases any buffer (frees native memory, returns a pooled
 * // buffer to its pool, or no-ops for GC-managed buffers):
 * BufferFactory.Default.allocate(1024.bytes).use { buf ->
 *     buf.writeInt(42)
 * }
 * ```
 */
interface CloseableBuffer {
    /**
     * Whether this buffer's native memory has been freed.
     * Once true, all read/write operations on this buffer will throw.
     */
    val isFreed: Boolean
}

/**
 * Executes [block] with this [PlatformBuffer] and releases it when the block completes by
 * calling [freeNativeMemory][PlatformBuffer.freeNativeMemory].
 *
 * What "release" means depends on the buffer, and [freeNativeMemory] dispatches correctly for each:
 * - [CloseableBuffer] (deterministic / native-memory buffers): frees the native memory.
 * - A buffer acquired from a buffer pool: decrements its refcount and returns it to the pool
 *   once all of its slices are also freed.
 * - GC-managed buffers and non-owning slices: [freeNativeMemory] is a no-op, so this is harmless.
 *
 * Because the release is always invoked — not gated on [CloseableBuffer] — this is safe, and the
 * recommended way, for any buffer whose ownership ends with the block, **including pooled buffers**
 * (an earlier version skipped non-[CloseableBuffer] buffers and silently failed to return pooled
 * buffers to their pool).
 */
inline fun <R> PlatformBuffer.use(block: (PlatformBuffer) -> R): R {
    var exception: Throwable? = null
    try {
        return block(this)
        // Mirrors the stdlib `use` contract: capture any Throwable so the release in `finally`
        // can attach a failing freeNativeMemory() as a suppressed exception, then rethrow.
    } catch (
        @Suppress("TooGenericExceptionCaught") e: Throwable,
    ) {
        exception = e
        throw e
    } finally {
        if (exception == null) {
            freeNativeMemory()
        } else {
            try {
                freeNativeMemory()
                // Preserve the original failure; a release failure is recorded as suppressed.
            } catch (
                @Suppress("TooGenericExceptionCaught") closeException: Throwable,
            ) {
                exception.addSuppressed(closeException)
            }
        }
    }
}
