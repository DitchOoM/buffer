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
     *
     * For a pooled or [deterministic] buffer every read and write after this call throws [IllegalStateException], on the
     * thread that called it and on any thread that learned of it (through a channel, a lock, a join). Using the buffer on
     * another thread while this call runs, with nothing that orders the two, is a bug in the caller: the use may still go
     * through, on memory that already belongs to someone else, and be refused only later. The strict mode of the test kit
     * finds such races in borrowed bytes.
     */
    fun freeNativeMemory() {}

    companion object
}
