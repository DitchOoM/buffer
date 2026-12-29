package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Non-closeable slice of a deterministic buffer (Unsafe or Direct).
 *
 * The parent buffer owns the native memory; this slice only provides a view.
 * [freeNativeMemory] is a no-op. All data operations and [nativeAddress]/[nativeSize]
 * are guarded: they throw [IllegalStateException] if the parent has been freed, preventing
 * use of stale memory.
 *
 * This is the deterministic-buffer equivalent of [FfmSliceBuffer] (JVM 21+).
 *
 */
abstract class DeterministicSliceBuffer :
    BaseJvmBuffer,
    NativeMemoryAccess {
    constructor(byteBuffer: ByteBuffer, isParentFreed: () -> Boolean) :
        super(byteBuffer, null, Lifetime.ParentState(isParentFreed))

    /** A slice of [parent] (a deterministic buffer or another slice of one), sharing its lifetime. */
    protected constructor(byteBuffer: ByteBuffer, parent: BaseJvmBuffer) : super(byteBuffer, parent)

    // --- NativeMemoryAccess ---

    /** Lazily resolved address of the sliced ByteBuffer's native memory region. */
    private val sliceAddress: Long by lazy { getDirectBufferAddress(byteBuffer) }

    override val nativeAddress: Long
        get() {
            checkAlive()
            return sliceAddress
        }

    override val nativeSize: Long
        get() {
            checkAlive()
            return capacity.toLong()
        }

    /** No-op — this slice does not own the native memory. */
    override fun freeNativeMemory() {
        // no-op: the slice does not own the backing native memory.
    }

    abstract override fun slice(byteOrder: ByteOrder): PlatformBuffer
}
