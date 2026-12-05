package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * A DirectJvmBuffer with deterministic cleanup via Unsafe.invokeCleaner (JVM 9+).
 *
 * Unlike regular DirectJvmBuffer which relies on GC for cleanup, this buffer
 * implements [CloseableBuffer] and frees native memory immediately when
 * [freeNativeMemory] is called.
 *
 * Use-after-free safety: its [BaseJvmBuffer.Lifetime.FreeFlag] makes every data operation
 * (all of which go through [byteBuffer]) throw [IllegalStateException] once freed.
 *
 * Slices return [DeterministicSliceBuffer] which does NOT implement [CloseableBuffer]
 * and checks the parent's freed state on [nativeAddress]/[nativeSize] access.
 */
abstract class DeterministicDirectJvmBuffer private constructor(
    private val direct: ByteBuffer,
    private val freeFlag: Lifetime.FreeFlag,
) : BaseJvmBuffer(direct, null, freeFlag),
    NativeMemoryAccess,
    CloseableBuffer {
    constructor(byteBuffer: ByteBuffer) : this(byteBuffer, Lifetime.FreeFlag())

    init {
        require(direct.isDirect) { "DeterministicDirectJvmBuffer requires a direct ByteBuffer" }
    }

    // --- NativeMemoryAccess ---

    internal val directAddress: Long by lazy { getDirectBufferAddress(direct) }

    override val nativeAddress: Long
        get() {
            checkAlive()
            return directAddress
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
            invokeCleanerFn?.invoke(direct)
        }
    }

    // --- Slicing ---

    abstract override fun slice(byteOrder: ByteOrder): PlatformBuffer
}
