package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferWrapper
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.PoolReleasable
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bufferEquals
import com.ditchoom.buffer.bufferHashCode

/**
 * Slice of a pooled buffer that tracks parent lifetime via reference counting.
 * When released, decrements the parent's refCount. The parent buffer is returned
 * to the pool only when all slices and the original chunk reference are released.
 *
 * Implements [PlatformBuffer] (writable) by delegating to [inner], which is the
 * concrete slice produced by the underlying buffer's `slice(byteOrder)`. Because
 * `PlatformBuffer.slice()` is contractually a `PlatformBuffer`, every slice
 * returned through a PooledBuffer is writable; writes propagate to the parent
 * buffer's underlying memory.
 *
 * ## Use-after-release safety
 *
 * A [TrackedSlice] aliases the pooled chunk's backing storage. Once the slice is
 * released **and** the parent's refcount reaches zero, that storage returns to the
 * pool's freelist and may be handed to the next acquirer. A retained reference to
 * a released slice would then silently read/write memory it no longer owns.
 *
 * To make that hazard fail fast instead of corrupting silently, every data-path
 * operation is explicitly overridden to call [checkNotReleased] before delegating
 * to [inner]. `PlatformBuffer by inner` delegation would otherwise forward each
 * call straight to the raw slice with no liveness check — including the methods
 * that carry default implementations, since Kotlin interface delegation shadows
 * defaults. The overrides are therefore exhaustive across the read, write,
 * absolute-index, bulk, search, fill and slice surfaces. The check is a single
 * plain field read (no locking, not volatile: a use on another thread that races the release is a bug in the caller, see
 * [PooledBuffer]); [ReadBuffer.unwrapFully] and the
 * `nativeMemoryAccess` / `managedMemoryAccess` extensions resolve through the same
 * guard, so interop bridges (`toNativeData`, `toByteArray`, …) fail fast too.
 *
 * Pure positional getters ([position], [limit], [byteOrder], [capacity],
 * [remaining]) are intentionally left to delegation: they touch no backing bytes,
 * so reading them on a released slice cannot corrupt memory.
 */
@OptIn(InternalBufferApi::class)
internal class TrackedSlice(
    internal val inner: PlatformBuffer,
    private val parent: PooledBuffer,
) : PooledState(0, parent.shared),
    PlatformBuffer by inner,
    BufferWrapper,
    PoolReleasable {
    // Mirrors [PooledBuffer]'s atomic-exactly-when-needed choice, and for the same reason: a
    // plain flag here is a lost update. Two threads releasing the SAME slice could both read
    // `released == false` before either wrote it, and each then call `parent.releaseRef()` — two
    // decrements for one slice, so the chunk returns to the pool while the acquirer still holds
    // its own reference. That is a use-after-free, and it is not hypothetical: it is what
    // `TrackedSliceDoubleReleaseLincheckTest` reproduces.
    //
    // The flag is the slice's own [PooledState] word (0 live, 1 released), so no `AtomicInt` object is made beside the slice.
    private val shared = parent.shared

    /** The chunk's handout: a slice is stale exactly when its chunk is. */
    override val generation: Int get() = parent.generation

    /** What [checkNotReleased] reads: a plain field beside the claimed word, for the reason given at [PooledBuffer]'s. */
    private var released = false

    /**
     * Fails fast if this slice has been released back to the pool. Mirrors
     * [PooledBuffer]'s `checkNotFreed` use-after-free contract (same exception
     * type and intent). Internal so [ReadBuffer.unwrapFully] can gate wrapper
     * resolution on it.
     */
    internal fun checkNotReleased() {
        if (released || parent.takenBack) throw IllegalStateException("Buffer slice has been released back to the pool")
    }

    override fun releaseToPool() {
        released = true // also for a caller that loses the claim below: its own later use has to be refused
        // Claim the release before acting on it, so exactly one caller ever reaches releaseRef().
        val claimed =
            if (shared) {
                casState(0, 1)
            } else {
                (loadState() == 0).also { if (it) storeState(1) }
            }
        if (claimed) {
            parent.releaseRef()
            retireState() // a late use of this slice reads released
        }
    }

    // PlatformBuffer-by-delegation would resolve freeNativeMemory() to inner.slice()'s
    // freeNativeMemory, which is detached from the parent's refcount and would never
    // return the underlying pooled buffer to the pool. Route through releaseToPool()
    // instead so consumer-facing `freeNativeMemory()` decrements the parent refcount.
    override fun freeNativeMemory() {
        releaseToPool()
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        checkNotReleased()
        parent.addRef()
        return TrackedSlice(inner.slice(byteOrder), parent)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkNotReleased()
        parent.addRef()
        // The range is checked by the inner slice: a bad one must leave the reference count where it was.
        val view =
            try {
                inner.slice(offset, length, byteOrder)
            } catch (e: Throwable) {
                parent.releaseRef()
                throw e
            }
        return TrackedSlice(view, parent)
    }

    override fun wrapped(): PlatformBuffer {
        checkNotReleased()
        return inner
    }

    // ========================================================================
    // PositionBuffer — cursor mutation
    // ========================================================================

    override fun setLimit(limit: Int) {
        checkNotReleased()
        inner.setLimit(limit)
    }

    override fun position(newPosition: Int) {
        checkNotReleased()
        inner.position(newPosition)
    }

    // ========================================================================
    // ReadBuffer — relative reads
    // ========================================================================

    override fun resetForRead() {
        checkNotReleased()
        inner.resetForRead()
    }

    override fun readByte(): Byte {
        checkNotReleased()
        return inner.readByte()
    }

    override fun readShort(): Short {
        checkNotReleased()
        return inner.readShort()
    }

    override fun readInt(): Int {
        checkNotReleased()
        return inner.readInt()
    }

    override fun readLong(): Long {
        checkNotReleased()
        return inner.readLong()
    }

    override fun readFloat(): Float {
        checkNotReleased()
        return inner.readFloat()
    }

    override fun readDouble(): Double {
        checkNotReleased()
        return inner.readDouble()
    }

    // ========================================================================
    // ReadBuffer — zero-copy views and byte-array reads
    // ========================================================================

    override fun readByteArray(size: Int): ByteArray {
        checkNotReleased()
        return inner.readByteArray(size)
    }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        checkNotReleased()
        inner.readInto(dst, offset, length)
    }

    // ========================================================================
    // ReadBuffer — absolute reads
    // ========================================================================

    override fun get(index: Int): Byte {
        checkNotReleased()
        return inner.get(index)
    }

    override fun getUnchecked(index: Int): Byte {
        checkNotReleased()
        return inner.getUnchecked(index)
    }

    override fun getShort(index: Int): Short {
        checkNotReleased()
        return inner.getShort(index)
    }

    override fun getInt(index: Int): Int {
        checkNotReleased()
        return inner.getInt(index)
    }

    override fun getLong(index: Int): Long {
        checkNotReleased()
        return inner.getLong(index)
    }

    override fun getLongUnchecked(index: Int): Long {
        checkNotReleased()
        return inner.getLongUnchecked(index)
    }

    override fun getFloat(index: Int): Float {
        checkNotReleased()
        return inner.getFloat(index)
    }

    override fun getDouble(index: Int): Double {
        checkNotReleased()
        return inner.getDouble(index)
    }

    // ========================================================================
    // ReadBuffer — bulk primitive reads
    // ========================================================================

    // ========================================================================
    // ReadBuffer — search & comparison
    // ========================================================================

    override fun contentEquals(other: ReadBuffer): Boolean {
        checkNotReleased()
        return inner.contentEquals(other)
    }

    override fun mismatch(other: ReadBuffer): Int {
        checkNotReleased()
        return inner.mismatch(other)
    }

    override fun indexOf(byte: Byte): Int {
        checkNotReleased()
        return inner.indexOf(byte)
    }

    // ========================================================================
    // ReadBuffer — hex / base64 transforms
    // ========================================================================

    // ========================================================================
    // WriteBuffer — relative writes
    // ========================================================================

    override fun resetForWrite() {
        checkNotReleased()
        inner.resetForWrite()
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        checkNotReleased()
        inner.writeByte(byte)
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        checkNotReleased()
        inner.writeBytes(bytes, offset, length)
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        checkNotReleased()
        inner.writeShort(short)
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        checkNotReleased()
        inner.writeInt(int)
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        checkNotReleased()
        inner.writeLong(long)
        return this
    }

    override fun writeFloat(float: Float): WriteBuffer {
        checkNotReleased()
        inner.writeFloat(float)
        return this
    }

    override fun writeDouble(double: Double): WriteBuffer {
        checkNotReleased()
        inner.writeDouble(double)
        return this
    }

    override fun write(buffer: ReadBuffer) {
        checkNotReleased()
        inner.write(buffer)
    }

    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) {
        checkNotReleased()
        inner.write(source, sourceOffset, length)
    }

    // ========================================================================
    // WriteBuffer — absolute writes
    // ========================================================================

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        checkNotReleased()
        inner.set(index, byte)
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        checkNotReleased()
        inner.set(index, short)
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        checkNotReleased()
        inner.set(index, int)
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        checkNotReleased()
        inner.set(index, long)
        return this
    }

    override fun set(
        index: Int,
        float: Float,
    ): WriteBuffer {
        checkNotReleased()
        inner.set(index, float)
        return this
    }

    override fun set(
        index: Int,
        double: Double,
    ): WriteBuffer {
        checkNotReleased()
        inner.set(index, double)
        return this
    }

    // ========================================================================
    // WriteBuffer — bulk primitive writes
    // ========================================================================

    // ========================================================================
    // ReadWriteBuffer — fill & masking
    // ========================================================================

    override fun fill(value: Byte): WriteBuffer {
        checkNotReleased()
        inner.fill(value)
        return this
    }

    override fun xorMask(
        mask: Int,
        maskOffset: Int,
    ) {
        checkNotReleased()
        inner.xorMask(mask, maskOffset)
    }

    override fun xorMaskCopy(
        source: ReadBuffer,
        mask: Int,
        maskOffset: Int,
    ) {
        checkNotReleased()
        inner.xorMaskCopy(source, mask, maskOffset)
    }

    // ========================================================================
    // Deprecated data-path overloads — still callable, still alias storage, so
    // they must fail fast too. Routed to the non-deprecated inner primitives.
    // ========================================================================

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)
}
