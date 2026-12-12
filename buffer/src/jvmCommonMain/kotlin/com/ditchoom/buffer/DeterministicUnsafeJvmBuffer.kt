package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * A DirectJvmBuffer-backed buffer with deterministic cleanup via Unsafe.freeMemory.
 *
 * Used on JVM 8 and Android where Unsafe.invokeCleaner is not available.
 * Allocates native memory with [UnsafeAllocator], wraps it as a DirectByteBuffer via
 * [UnsafeMemory.tryWrapAsDirectByteBuffer], and delegates all buffer operations to
 * [BaseJvmBuffer]. Implements [CloseableBuffer] — callers must call [freeNativeMemory]
 * or use `buffer.use {}`.
 *
 * Use-after-free safety: its [BaseJvmBuffer.Lifetime.FreeFlag] makes every data operation
 * (all of which go through [byteBuffer]) throw [IllegalStateException] once freed.
 * Metadata operations (position, limit, capacity) still work after free because
 * [BaseJvmBuffer] captures a separate `Buffer` reference at construction time.
 *
 * Slices return [DeterministicSliceBuffer] which does NOT implement [CloseableBuffer]
 * and checks the parent's freed state on [nativeAddress]/[nativeSize] access.
 */
abstract class DeterministicUnsafeJvmBuffer private constructor(
    byteBuffer: ByteBuffer,
    internal val unsafeAddress: Long,
    private val freeFlag: Lifetime.FreeFlag,
) : BaseJvmBuffer(byteBuffer, null, freeFlag),
    NativeMemoryAccess,
    CloseableBuffer {
    constructor(byteBuffer: ByteBuffer, unsafeAddress: Long) : this(byteBuffer, unsafeAddress, Lifetime.FreeFlag())

    init {
        require(byteBuffer.isDirect) { "DeterministicUnsafeJvmBuffer requires a direct ByteBuffer" }
    }

    // --- NativeMemoryAccess ---

    override val nativeAddress: Long
        get() {
            checkAlive()
            return unsafeAddress
        }

    override val nativeSize: Long
        get() {
            checkAlive()
            return capacity.toLong()
        }

    // --- CloseableBuffer ---

    override val isFreed: Boolean get() = !freeFlag.isAlive

    override fun freeNativeMemory() {
        if (freeFlag.isAlive) {
            freeFlag.free()
            UnsafeAllocator.freeMemory(unsafeAddress)
        }
    }

    // --- Slicing ---

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        checkAlive()
        return sliceImpl(byteOrder)
    }

    protected abstract fun sliceImpl(byteOrder: ByteOrder): PlatformBuffer

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkAlive()
        checkAbsoluteReadRange(offset, length)
        return sliceRangeImpl(offset, length, byteOrder)
    }

    /** The view of `[offset, offset + length)`, range already checked and this buffer known alive. */
    protected abstract fun sliceRangeImpl(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer

    companion object
}
