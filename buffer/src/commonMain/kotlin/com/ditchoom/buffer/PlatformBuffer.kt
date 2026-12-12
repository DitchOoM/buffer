package com.ditchoom.buffer

/**
 * Primary buffer interface combining read/write operations with platform lifecycle support.
 *
 * All buffer implementations on every platform implement this interface.
 *
 * ## Creation
 *
 * Use [BufferFactory] to create buffers:
 * ```kotlin
 * val buf = BufferFactory.Default.allocate(1024.bytes)
 * val wrapped = BufferFactory.Default.wrap(byteArray)
 * ```
 *
 * @see BufferFactory for buffer creation
 */
interface PlatformBuffer : ReadWriteBuffer {
    /**
     * Returns a writable view over the bytes from `position` to `limit`. Narrows
     * the [ReadBuffer.slice] return type from `ReadBuffer` to `PlatformBuffer`
     * because every PlatformBuffer-backed slice implementation in this library
     * is itself a PlatformBuffer (writes through the slice propagate to the
     * parent's underlying memory). Read-only buffers like `NSDataBuffer` keep
     * the wider `ReadBuffer.slice()` since they don't implement PlatformBuffer.
     */
    override fun slice(byteOrder: ByteOrder): PlatformBuffer

    /** The absolute-range [ReadBuffer.slice], narrowed to a writable view: writes through it reach this buffer's memory. */
    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer

    /**
     * Frees native memory resources.
     * No-op on platforms where GC handles cleanup (JVM, JS, Apple ARC).
     * For pool-acquired buffers, returns the buffer to its pool instead of freeing.
     */
    fun freeNativeMemory() {}

    @Deprecated(
        "unwrap() only peels one layer and requires callers to cast to PlatformBuffer first, " +
            "which breaks on TrackedSlice and other non-PlatformBuffer wrappers. " +
            "Use ReadBuffer.unwrapFully() for concrete type access, or " +
            "nativeMemoryAccess/managedMemoryAccess extensions for interface-based dispatch.",
        ReplaceWith("(this as ReadBuffer).unwrapFully()", "com.ditchoom.buffer.unwrapFully"),
    )
    fun unwrap(): PlatformBuffer = this

    companion object
}
