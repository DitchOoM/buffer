@file:OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * For a view that reads another buffer only while it is lent: [viewed] checks the lending is still on and returns the buffer
 * it reads, whose position and limit are the view's own. [unwrapFully] follows it, so a bulk copy, a text decode or a
 * native-memory access of a view reaches the platform buffer and keeps its fast path.
 */
@InternalBufferApi
interface ViewWrapper {
    fun viewed(): ReadBuffer
}

/** A borrowed view (a loop callback's, a [ReadView]'s) or a slice of it was used after its scope ended: copy what must outlive it inside the scope. */
class ViewGone internal constructor() :
    IllegalStateException("a borrowed view was used after its scope ended: copy what must outlive it inside the scope")

/**
 * The bytes a loop callback's codec decodes from, lent for one callback. A receiver makes one and, for each frame, [lend]s it
 * the frame's bytes, decodes, runs the callback and [end]s it: nothing is allocated per frame. Every read of the view, and of
 * any slice a codec took from it ([slice], `readBytes`), checks the lending first, so a use after [end] throws [ViewGone].
 *
 * Its position and limit are the lent buffer's own, so a decoder moves the lent buffer as it reads, and [viewed] hands the
 * lent buffer to bulk copies (see [ViewWrapper]).
 *
 * In strict mode ([StrictBorrows]) every read pins the view, and an [end] while a read on another thread is under way throws
 * [ReleasedWhileInUse] (and is recorded), where the generation check alone can miss a read that passed it just before.
 *
 * A codec whose value *is* the view (`decode` returns the buffer it was given) would hand out the one object that is lent
 * again for the next frame: a receiver passes every decoded value through [valueOf], which swaps the view for a slice of
 * this frame (checked against this frame for good). A slice a codec took itself is already one, so every value is caught at
 * any later time.
 */
@InternalBufferApi
class LoopView : CheckedView() {
    /**
     * Moves on at every [end]; a lease is the value it had when its frame was lent. A plain field: every read of the view checks
     * it, and a volatile read there makes the compiler load the lent buffer, its memory and its limit again at each byte. A use
     * that comes after [end], on its thread or on one that learned of it, sees it; strict mode is for the ones that race it.
     */
    private var turn: Long = 0

    /** [turn] for strict mode, whose pins need one order of this write and the reads of the pin count. */
    @Volatile
    private var strictTurn: Long = 0

    private var lease: Long = -1
    private var lent: ReadBuffer = ReadBuffer.EMPTY_BUFFER
    private val pins = AtomicInt(0)

    /** Lends [bytes] until [end]. */
    fun lend(bytes: ReadBuffer) {
        lent = bytes
        lease = turn
    }

    /** Ends the lending: every use of this view or a slice of it throws [ViewGone] from here on. */
    fun end() {
        turn = lease + 1
        if (!StrictBorrows.enabled) return
        // Strict: the turn moved first, so a read that pins after this sees it, and one that pinned before is seen here.
        strictTurn = turn
        if (pins.load() != 0) {
            val failure = ReleasedWhileInUse("a loop callback's view")
            StrictBorrows.failed(failure)
            throw failure
        }
    }

    /**
     * [value] as a receiver hands it to its callback: the same value, except that the view itself (a codec that decoded to
     * the buffer it was given) becomes a slice of this frame's unread bytes, which a later lending never revalidates. An
     * identity check: nothing is allocated for any other value.
     */
    @Suppress("UNCHECKED_CAST")
    fun <T> valueOf(value: T): T = if (value === this) slice() as T else value

    internal fun isLent(lease: Long): Boolean = turn == lease && (!StrictBorrows.enabled || strictTurn <= lease)

    override fun live(): ReadBuffer {
        val bytes = lent
        if (!isLent(lease)) throw ViewGone()
        return bytes
    }

    override fun pins(): AtomicInt = pins

    override fun sliceOf(inner: ReadBuffer): ReadBuffer = LoopViewSlice(this, lease, inner)

    override fun toString(): String = if (isLent(lease)) "LoopView(${lent.remaining()} bytes)" else "LoopView(over)"
}

/** A slice a codec took from a [LoopView]: valid for the frame it was taken in. */
internal class LoopViewSlice(
    private val view: LoopView,
    private val lease: Long,
    private val bytes: ReadBuffer,
) : CheckedView() {
    override fun live(): ReadBuffer {
        if (!view.isLent(lease)) throw ViewGone()
        return bytes
    }

    override fun pins(): AtomicInt = view.pins()

    override fun sliceOf(inner: ReadBuffer): ReadBuffer = LoopViewSlice(view, lease, inner)

    override fun toString(): String = if (view.isLent(lease)) "LoopViewSlice(${bytes.remaining()} bytes)" else "LoopViewSlice(over)"
}

/** The reads of a view, each after a check that it is still lent; the bytes are a buffer the view forwards to. */
@InternalBufferApi
sealed class CheckedView :
    ReadBuffer,
    ViewWrapper {
    /** The buffer the view reads, or [ViewGone]. */
    internal abstract fun live(): ReadBuffer

    internal abstract fun pins(): AtomicInt

    /** A slice [inner] of the buffer this view reads, valid for exactly as long as this view is. */
    internal abstract fun sliceOf(inner: ReadBuffer): ReadBuffer

    // Strict: a bulk copy cannot be pinned for its length, so the walk stops here and the copy reads through the pinned
    // methods below (slower, and only in tests).
    override fun viewed(): ReadBuffer {
        val bytes = live()
        return if (StrictBorrows.enabled) this else bytes
    }

    private inline fun <R> use(op: (ReadBuffer) -> R): R {
        if (!StrictBorrows.enabled) return op(live())
        val pins = pins()
        pins.fetchAndAdd(1)
        try {
            return op(live())
        } finally {
            pins.fetchAndAdd(-1)
        }
    }

    override val byteOrder: ByteOrder get() = use { it.byteOrder }
    override val generation: Int get() = use { it.generation }

    override fun setLimit(limit: Int) = use { it.setLimit(limit) }

    override fun limit(): Int = use { it.limit() }

    override fun position(): Int = use { it.position() }

    override fun position(newPosition: Int) = use { it.position(newPosition) }

    override fun remaining(): Int = use { it.remaining() }

    override fun hasRemaining(): Boolean = use { it.hasRemaining() }

    override fun resetForRead() = use { it.resetForRead() }

    override fun readByte(): Byte = use { it.readByte() }

    override fun get(index: Int): Byte = use { it[index] }

    override fun getUnchecked(index: Int): Byte = use { it.getUnchecked(index) }

    override fun getLongUnchecked(index: Int): Long = use { it.getLongUnchecked(index) }

    override fun slice(byteOrder: ByteOrder): ReadBuffer = sliceOf(use { it.slice(byteOrder) })

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): ReadBuffer = sliceOf(use { it.slice(offset, length, byteOrder) })

    override fun readByteArray(size: Int): ByteArray = use { it.readByteArray(size) }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) = use { it.readInto(dst, offset, length) }

    override fun readShort(): Short = use { it.readShort() }

    override fun getShort(index: Int): Short = use { it.getShort(index) }

    override fun readInt(): Int = use { it.readInt() }

    override fun getInt(index: Int): Int = use { it.getInt(index) }

    override fun readFloat(): Float = use { it.readFloat() }

    override fun getFloat(index: Int): Float = use { it.getFloat(index) }

    override fun readLong(): Long = use { it.readLong() }

    override fun getLong(index: Int): Long = use { it.getLong(index) }

    override fun readDouble(): Double = use { it.readDouble() }

    override fun getDouble(index: Int): Double = use { it.getDouble(index) }

    override fun contentEquals(other: ReadBuffer): Boolean = use { it.contentEquals(other) }

    override fun mismatch(other: ReadBuffer): Int = use { it.mismatch(other) }

    override fun indexOf(byte: Byte): Int = use { it.indexOf(byte) }

    override fun equals(other: Any?): Boolean = other is ReadBuffer && use { it == other }

    override fun hashCode(): Int = use { it.hashCode() }
}
