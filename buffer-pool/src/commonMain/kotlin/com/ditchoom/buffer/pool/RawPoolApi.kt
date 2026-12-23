package com.ditchoom.buffer.pool

/**
 * Marks [BufferPool.acquireRaw] and [BufferPool.releaseRaw]: pooled buffers with no [PooledBuffer]
 * handle, so a take and give-back allocate nothing.
 *
 * For library code that owns a buffer's whole lifecycle (a socket read loop, a frame assembler).
 * Applications keep [BufferPool.acquire]: its handle refuses use after free, and a raw buffer cannot.
 *
 * The contract the caller takes on:
 * - Return every raw buffer with [BufferPool.releaseRaw] exactly once, to the pool it came from.
 * - Never touch it after releasing it: the next acquirer owns it.
 * - Never free it with `freeNativeMemory()`: that frees the storage instead of returning it.
 *
 * Misuse fails with a [RawReleaseException] in debug builds and tests (JVM with assertions on,
 * Kotlin/Native debug binaries); release builds skip the checks and stay allocation-free.
 */
@RequiresOptIn(
    message = "Raw pool buffers carry no use-after-free guard; release each exactly once to its own pool.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class RawPoolApi

/**
 * A [BufferPool.releaseRaw] that broke the raw contract, or a [BufferPool.release] of a view; the buffer was not cached.
 *
 * [PooledHandle] and [LentView] are always checked. [AlreadyCached] and [MoreReleasesThanAcquires] are checked in
 * debug builds and tests only, without allocating: a walk of the buffer's size-class stack for the
 * same buffer, and a count of the pool's raw buffers out.
 */
sealed class RawReleaseException(
    message: String,
) : IllegalStateException(message) {
    /** A handle from [BufferPool.acquire]; return it with `freeNativeMemory()`. */
    class PooledHandle : RawReleaseException("a PooledBuffer handle goes back with freeNativeMemory(), not releaseRaw")

    /** A view of memory that is lent (a run of segments, a slice): it ends with `freeNativeMemory()`, or with its owner. */
    class LentView :
        RawReleaseException("a view of lent memory is not the pool's to take back: free it, and release the buffer it was cut from")

    /** The buffer is cached in this pool already: a double release with nobody taking it in between. */
    class AlreadyCached : RawReleaseException("buffer released twice: it is already cached in this pool")

    /**
     * This pool has no raw buffer out to take this one back: a double release after another holder
     * took the buffer, or a buffer from another pool.
     */
    class MoreReleasesThanAcquires :
        RawReleaseException("more raw releases than raw acquires: a double release, or a buffer from another pool")
}
