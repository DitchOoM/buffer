package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferWrapper
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bufferEquals
import com.ditchoom.buffer.bufferHashCode

/**
 * A buffer wrapper that returns its inner buffer to a pool when all references are released.
 *
 * Created by [BufferPool.acquire] to make pool-acquired buffers transparent.
 *
 * Uses reference counting to track outstanding slices. The inner buffer is returned
 * to the pool only when the chunk itself AND all slices created from it are released.
 * This prevents the pool from reusing memory that is still referenced by slices.
 *
 * All read/write operations throw [IllegalStateException] after [freeNativeMemory] is called,
 * preventing use-after-free bugs where the inner buffer may have been reused by another caller.
 *
 * That holds on the thread that called it and on any thread that learned of the call (a channel, a lock, a join orders the
 * two). A use on another thread that races the call is a bug in the caller, which this check does not promise to catch: it
 * could always come between the check and the access.
 */
@OptIn(InternalBufferApi::class)
internal class PooledBuffer(
    internal val inner: PlatformBuffer,
    internal val pool: BufferPool,
    override val generation: Int,
) : PooledState(1, pool.threadingMode == ThreadingMode.MultiThreaded), // 1 for the chunk reference in StreamProcessor
    PlatformBuffer by inner,
    BufferWrapper {
    /**
     * Whether this chunk's references may be taken and dropped from more than one thread.
     *
     * Atomic reference counting is **not free**: on x86_64 it measured ~33% slower on the
     * slice/read/release path (70.4M -> 47.5M ops/s, medians over three alternating rounds), and
     * neither a CAS retry loop nor a single fetch-and-add avoided that — the cost is the atomic
     * RMW itself, not the choice of primitive. On ARM64 (LSE) it was free. So the count is atomic
     * exactly when correctness requires it and plain otherwise, rather than everywhere or nowhere.
     *
     * `SingleThreaded` is [BufferPool]'s default and the single-consumer hot path; it keeps the
     * plain counter and is unchanged. `MultiThreaded` pools — the ones a buffer shared and
     * released across more than one thread or coroutine must come from — pay for the safety they
     * actually need.
     *
     * `internal` rather than private: [TrackedSlice] makes the same atomic-exactly-when-needed
     * choice for its own released flag, and it must make it the same way this does — a slice whose
     * guard is plain while its parent's is atomic is a lost update waiting to happen.
     */
    internal val shared = pool.threadingMode == ThreadingMode.MultiThreaded

    // The reference count (low 30 bits) and the freed flag (bit 30) are ONE word, kept in this object ([PooledState]):
    // no counter objects beside the handle. A `SingleThreaded` pool's handle writes it with plain stores, a
    // `MultiThreaded` pool's with compare-and-set; the counting and the freed guard are as they were when each was its own field.

    /**
     * What [checkNotFreed] reads before every operation: a plain field, written before the count is touched, not [loadState].
     * A volatile read there makes the compiler load everything behind it again at each byte (`inner`, its memory, its limit),
     * which cost a byte loop on the JVM 10 to 30 times its speed. A use that comes after [freeNativeMemory], on the freeing
     * thread or on one that learned of it, is refused as before. One that races it is refused once the thread sees the write;
     * it was never safe, because the free could always land between the check and the access.
     */
    private var freed = false

    /** The pool took the memory back over the heads of the slices ([takeBack]): what a slice reads beside its own flag. Plain, as [freed]. */
    internal var takenBack = false
        private set

    private fun checkNotFreed() {
        if (freed) throw IllegalStateException("Buffer has been freed and returned to pool")
    }

    internal fun addRef() {
        if (!shared) {
            storeState(loadState() + 1)
            return
        }
        // Resurrection from zero is refused: it would hand out a slice onto storage another
        // acquirer already owns. Increment-if-nonzero, not increment-then-undo: the undo published a
        // transient count that a concurrent addRef() could read as a live reference and accept, so
        // the refusal leaked exactly the reference it existed to prevent. Lincheck's counterexample
        // (PooledBufferLincheckTest): both callers race addRef() on a fully released chunk; one
        // increments 0 -> 1 and is descheduled before undoing, the second reads `previous == 1`,
        // passes this guard and returns normally, and the count is left at 1 so the next
        // releaseRef() hands `inner` back to the pool a second time — #374's double release by
        // another route. A CAS loop never makes a rejected reference visible, and costs the same:
        // the measurement in [shared] found the atomic RMW itself to be the expense, with a retry
        // loop and a single fetch-and-add indistinguishable.
        while (true) {
            val current = loadState()
            if (current and STATE_REFS == 0) {
                throw IllegalStateException("PooledBuffer.addRef() after the last reference was released")
            }
            if (casState(current, current + 1)) return
        }
    }

    internal fun releaseRef() {
        val remaining =
            if (shared) {
                // A decrement below zero is refused and leaves the count where it was.
                var left: Int
                while (true) {
                    val current = loadState()
                    if (current and STATE_REFS == 0 && wasTakenBack(current)) return
                    check(current and STATE_REFS != 0) { OVER_RELEASED }
                    if (casState(current, current - 1)) {
                        left = (current and STATE_REFS) - 1
                        break
                    }
                }
                left
            } else {
                val current = loadState()
                if (current and STATE_REFS == 0 && wasTakenBack(current)) return
                check(current and STATE_REFS != 0) { OVER_RELEASED }
                storeState(current - 1)
                (current and STATE_REFS) - 1
            }
        // Exactly one caller observes the 1 -> 0 transition, so the chunk is returned once.
        if (remaining == 0) {
            pool.release(inner)
            retireState() // the word's slot goes back (Kotlin/Native); a late use of this handle reads freed
        }
    }

    /** A slice given back after [takeBack] holds nothing. Where the word lives in a slab it may be retired already, then the flag says it. */
    private fun wasTakenBack(state: Int): Boolean = state and STATE_TAKEN_BACK != 0 || takenBack

    /**
     * For [BufferPool.release]: the memory goes back now, whoever still holds a slice. Gives the raw buffer to the one caller
     * that ends this handle, null to any other and after a [freeNativeMemory] (the slices' last reference returns it then).
     * From here on the handle and every slice of it are refused.
     */
    internal fun takeBack(): PlatformBuffer? {
        freed = true
        while (true) {
            val current = loadState()
            if (current and STATE_FREED != 0) return null
            if (!shared) {
                storeState(STATE_FREED or STATE_TAKEN_BACK)
                break
            }
            if (casState(current, STATE_FREED or STATE_TAKEN_BACK)) break
        }
        takenBack = true
        retireState()
        return inner
    }

    override fun freeNativeMemory() {
        freed = true // also for a caller that loses the claim below: its own later use has to be refused
        // Claim the free before acting on it: exactly one caller sees the flag go up, and only that caller drops the reference.
        val claimed =
            if (shared) {
                var won: Boolean
                while (true) {
                    val current = loadState()
                    if (current and STATE_FREED != 0) {
                        won = false
                        break
                    }
                    if (casState(current, current or STATE_FREED)) {
                        won = true
                        break
                    }
                }
                won
            } else {
                val current = loadState()
                (current and STATE_FREED == 0).also { if (it) storeState(current or STATE_FREED) }
            }
        if (claimed) releaseRef()
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        checkNotFreed()
        addRef()
        return TrackedSlice(inner.slice(byteOrder), this)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkNotFreed()
        addRef()
        // The range is checked by the inner slice: a bad one must leave the reference count where it was.
        val view =
            try {
                inner.slice(offset, length, byteOrder)
            } catch (e: Throwable) {
                releaseRef()
                throw e
            }
        return TrackedSlice(view, this)
    }

    fun close() {
        freeNativeMemory()
    }

    override fun wrapped(): PlatformBuffer {
        checkNotFreed()
        return inner
    }

    // ========================================================================
    // PositionBuffer
    // ========================================================================

    override val byteOrder: ByteOrder get() = inner.byteOrder

    override fun position(): Int = inner.position()

    override fun position(newPosition: Int) {
        checkNotFreed()
        inner.position(newPosition)
    }

    override fun limit(): Int = inner.limit()

    override fun setLimit(limit: Int) {
        checkNotFreed()
        inner.setLimit(limit)
    }

    // ========================================================================
    // ReadWriteBuffer
    // ========================================================================

    override val capacity: Int get() = inner.capacity

    // ========================================================================
    // ReadBuffer — relative reads
    // ========================================================================

    override fun resetForRead() {
        checkNotFreed()
        inner.resetForRead()
    }

    override fun readByte(): Byte {
        checkNotFreed()
        return inner.readByte()
    }

    override fun readByteArray(size: Int): ByteArray {
        checkNotFreed()
        return inner.readByteArray(size)
    }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        checkNotFreed()
        inner.readInto(dst, offset, length)
    }

    override fun readShort(): Short {
        checkNotFreed()
        return inner.readShort()
    }

    override fun readInt(): Int {
        checkNotFreed()
        return inner.readInt()
    }

    override fun readLong(): Long {
        checkNotFreed()
        return inner.readLong()
    }

    override fun readFloat(): Float {
        checkNotFreed()
        return inner.readFloat()
    }

    override fun readDouble(): Double {
        checkNotFreed()
        return inner.readDouble()
    }

    // ========================================================================
    // ReadBuffer — absolute reads
    // ========================================================================

    override fun get(index: Int): Byte {
        checkNotFreed()
        return inner.get(index)
    }

    override fun getShort(index: Int): Short {
        checkNotFreed()
        return inner.getShort(index)
    }

    override fun getInt(index: Int): Int {
        checkNotFreed()
        return inner.getInt(index)
    }

    override fun getLong(index: Int): Long {
        checkNotFreed()
        return inner.getLong(index)
    }

    override fun getFloat(index: Int): Float {
        checkNotFreed()
        return inner.getFloat(index)
    }

    override fun getDouble(index: Int): Double {
        checkNotFreed()
        return inner.getDouble(index)
    }

    // ========================================================================
    // WriteBuffer — relative writes
    // ========================================================================

    override fun resetForWrite() {
        checkNotFreed()
        inner.resetForWrite()
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        checkNotFreed()
        inner.writeByte(byte)
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        checkNotFreed()
        inner.writeBytes(bytes, offset, length)
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        checkNotFreed()
        inner.writeShort(short)
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        checkNotFreed()
        inner.writeInt(int)
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        checkNotFreed()
        inner.writeLong(long)
        return this
    }

    override fun writeFloat(float: Float): WriteBuffer {
        checkNotFreed()
        inner.writeFloat(float)
        return this
    }

    override fun writeDouble(double: Double): WriteBuffer {
        checkNotFreed()
        inner.writeDouble(double)
        return this
    }

    override fun write(buffer: ReadBuffer) {
        checkNotFreed()
        inner.write(buffer)
    }

    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) {
        checkNotFreed()
        inner.write(source, sourceOffset, length)
    }

    // ========================================================================
    // WriteBuffer — absolute writes
    // ========================================================================

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        checkNotFreed()
        inner.set(index, byte)
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        checkNotFreed()
        inner.set(index, short)
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        checkNotFreed()
        inner.set(index, int)
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        checkNotFreed()
        inner.set(index, long)
        return this
    }

    override fun set(
        index: Int,
        float: Float,
    ): WriteBuffer {
        checkNotFreed()
        inner.set(index, float)
        return this
    }

    override fun set(
        index: Int,
        double: Double,
    ): WriteBuffer {
        checkNotFreed()
        inner.set(index, double)
        return this
    }

    // ========================================================================
    // ReadWriteBuffer — masking
    // ========================================================================

    override fun xorMask(
        mask: Int,
        maskOffset: Int,
    ) {
        checkNotFreed()
        inner.xorMask(mask, maskOffset)
    }

    override fun xorMaskCopy(
        source: ReadBuffer,
        mask: Int,
        maskOffset: Int,
    ) {
        checkNotFreed()
        inner.xorMaskCopy(source, mask, maskOffset)
    }

    // ========================================================================
    // ReadBuffer — search & comparison (delegate to inner for optimized impls)
    // ========================================================================

    override fun contentEquals(other: ReadBuffer): Boolean {
        checkNotFreed()
        return inner.contentEquals(other)
    }

    override fun mismatch(other: ReadBuffer): Int {
        checkNotFreed()
        return inner.mismatch(other)
    }

    override fun indexOf(byte: Byte): Int {
        checkNotFreed()
        return inner.indexOf(byte)
    }

    // ========================================================================
    // WriteBuffer — fill (delegate to inner for optimized impls)
    // ========================================================================

    override fun fill(value: Byte): WriteBuffer {
        checkNotFreed()
        inner.fill(value)
        return this
    }

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)
}

/** The freed flag, above the 30 bits that count references. */
private const val STATE_FREED = 1 shl 30
private const val STATE_REFS = STATE_FREED - 1
private const val STATE_TAKEN_BACK = 1 shl 31
private const val OVER_RELEASED = "PooledBuffer.releaseRef() called more times than it was retained"
