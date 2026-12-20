@file:OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** [ReadView.over] was called while the view was already over a range: one view serves one scope at a time. */
class ViewInUse internal constructor() :
    IllegalStateException("a ReadView is already over a range: its scope must end before it is pointed again")

/**
 * A reusable read-only view of a range of another buffer, with a position and limit of its own. A consumer allocates one per
 * reader and points it at each received message with [over]: nothing is allocated per message, where `slice()` allocates a
 * new object every time. N readers of one message each hold a view, so each has its own cursor, on its own thread if need be.
 *
 * It reads the base with absolute reads only, so it never moves the base's position or limit and any number of views can
 * cover the same base at once (the base must not be written meanwhile). Positions and indexes are relative to the range:
 * 0 is the range's first byte. Its byte order is the base's.
 *
 * The range is lent for the block of [over] only. After the block every use throws [ViewGone], and pointing the view again
 * from inside its own block throws [ViewInUse], so a scope can neither be invalidated under a reader nor be left open. A
 * view belongs to one reader at a time: do not share it between threads. [slice] and [readByteArray] allocate by design.
 * A slice taken from the view ends with the scope too (a use after the block throws [ViewGone]), so nothing taken from a
 * view outlives its message: copy what must (`factory.allocate(n).write(view)`, or [readInto]).
 *
 * Bulk reads never go byte by byte: a write of the view, [readInto], [readByteArray] and a UTF-8 [readText] reach the
 * base through its absolute bulk paths (an array copy, a memmove, an absolute `ByteBuffer` copy), at the view's range.
 */
class ReadView : ReadBuffer {
    private var base: ReadBuffer = ReadBuffer.EMPTY_BUFFER
    private var start = 0
    private var size = 0
    private var pos = 0
    private var lim = 0
    private var live = false

    /** Moves on at every end of a scope; a slice holds the value it was taken at. */
    private var turn = 0
    private val pins = AtomicInt(0)
    private var staging: ByteArray = NO_STAGING

    /** Points this view at [length] bytes of [base] from absolute index [from], position 0, runs [block], then ends the lending. */
    inline fun <R> over(
        base: ReadBuffer,
        from: Int,
        length: Int,
        block: (ReadView) -> R,
    ): R {
        lend(base, from, length)
        try {
            return block(this)
        } finally {
            end()
        }
    }

    @PublishedApi
    internal fun lend(
        base: ReadBuffer,
        from: Int,
        length: Int,
    ) {
        if (live) throw ViewInUse()
        require(from >= 0 && length >= 0 && from.toLong() + length <= base.limit()) {
            "range [$from, $from+$length) is outside the base's limit ${base.limit()}"
        }
        this.base = base
        start = from
        size = length
        pos = 0
        lim = length
        live = true
    }

    @PublishedApi
    internal fun end() {
        live = false
        turn++
        base = ReadBuffer.EMPTY_BUFFER
        start = 0
        size = 0
        pos = 0
        lim = 0
        // Strict: the scope is over first, so a slice read that pins after this sees it, and one that pinned before is seen here.
        if (StrictBorrows.enabled && pins.load() != 0) {
            val failure = ReleasedWhileInUse("a ReadView")
            StrictBorrows.failed(failure)
            throw failure
        }
    }

    internal fun isLent(lease: Int): Boolean = live && turn == lease

    internal fun pins(): AtomicInt = pins

    private fun b(): ReadBuffer {
        if (!live) throw ViewGone()
        return base
    }

    private fun need(n: Int): ReadBuffer {
        val buffer = b()
        if (n < 0 || lim - pos < n) {
            throw BufferUnderflowException("Buffer underflow: cannot read $n byte(s) at position $pos (limit=$lim)")
        }
        return buffer
    }

    private fun at(
        index: Int,
        n: Int,
    ): Int {
        if (index < 0 || index.toLong() + n > lim) {
            throw BufferUnderflowException("Index out of bounds: cannot read $n byte(s) at index $index (limit=$lim)")
        }
        return start + index
    }

    override val byteOrder: ByteOrder get() = b().byteOrder
    override val generation: Int get() = b().generation

    override fun setLimit(limit: Int) {
        b()
        checkLimitBounds(limit, size)
        lim = limit
        if (pos > limit) pos = limit
    }

    override fun limit(): Int {
        b()
        return lim
    }

    override fun position(): Int {
        b()
        return pos
    }

    override fun position(newPosition: Int) {
        b()
        if (newPosition < 0 || newPosition > lim) {
            throw IllegalArgumentException("position $newPosition is outside 0..$lim")
        }
        pos = newPosition
    }

    override fun remaining(): Int {
        b()
        return lim - pos
    }

    override fun hasRemaining(): Boolean {
        b()
        return pos < lim
    }

    override fun resetForRead() {
        b()
        lim = pos
        pos = 0
    }

    override fun readByte(): Byte {
        val buffer = need(1)
        return buffer[start + pos++]
    }

    override operator fun get(index: Int): Byte = b()[at(index, 1)]

    override fun getUnchecked(index: Int): Byte = get(index)

    override fun getLongUnchecked(index: Int): Long = getLong(index)

    override fun readShort(): Short {
        val buffer = need(2)
        val v = buffer.getShort(start + pos)
        pos += 2
        return v
    }

    override fun getShort(index: Int): Short = b().getShort(at(index, 2))

    override fun readInt(): Int {
        val buffer = need(4)
        val v = buffer.getInt(start + pos)
        pos += 4
        return v
    }

    override fun getInt(index: Int): Int = b().getInt(at(index, 4))

    override fun readLong(): Long {
        val buffer = need(8)
        val v = buffer.getLong(start + pos)
        pos += 8
        return v
    }

    override fun getLong(index: Int): Long = b().getLong(at(index, 8))

    override fun readFloat(): Float = Float.fromBits(readInt())

    override fun getFloat(index: Int): Float = Float.fromBits(getInt(index))

    override fun readDouble(): Double = Double.fromBits(readLong())

    override fun getDouble(index: Int): Double = Double.fromBits(getLong(index))

    override fun slice(byteOrder: ByteOrder): ReadBuffer = ReadViewSlice(this, turn, b().slice(start + pos, lim - pos, byteOrder))

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): ReadBuffer {
        val from = at(offset, length)
        return ReadViewSlice(this, turn, b().slice(from, length, byteOrder))
    }

    // Allocates by contract (the interface returns a ByteArray); a caller who wants none reads through readInto or the view.
    @Suppress("NoByteArrayInProd")
    override fun readByteArray(size: Int): ByteArray {
        val buffer = need(size)
        val out = ByteArray(size)
        getRangeInto(buffer, start + pos, out, 0, size)
        pos += size
        return out
    }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        val buffer = need(length)
        getRangeInto(buffer, start + pos, dst, offset, length)
        pos += length
    }

    /**
     * What `target.write(view)` does: the unread bytes go to [target] by one absolute range write of the base (an array copy, a
     * memmove or an absolute buffer copy, whichever the two buffers have), the base's cursor stays, and this view reads to its limit.
     */
    internal fun drainTo(target: WriteBuffer) {
        val buffer = b()
        val n = lim - pos
        if (n == 0) return
        target.write(buffer, start + pos, n)
        pos = lim
    }

    /**
     * The shared UTF-8 body of [readText] for a view: decoded in place from the base's backing array when it has one, else after
     * one bulk copy into this view's staging array (kept and reused, so a steady reader allocates nothing). Atomic on rejection.
     */
    internal fun <D> readTextIn(
        length: Int,
        policy: TextPolicy<*, D>,
    ): D {
        val buffer = need(length)
        val from = start + pos
        val decoded = buffer.decodeUtf8RangePlatform(from, length)
        if (decoded != null) {
            pos += length
            return policy.decoded(decoded)
        }
        val managed = buffer.managedMemoryAccess
        val bytes: ByteArray
        val offset: Int
        if (managed != null) {
            bytes = managed.backingArray
            offset = managed.arrayOffset + from
        } else {
            bytes = staged(length)
            getRangeInto(buffer, from, bytes, 0, length)
            offset = 0
        }
        val value =
            try {
                bytes.decodeToString(offset, offset + length, throwOnInvalidSequence = true)
            } catch (
                @Suppress("SwallowedException") e: CharacterCodingException,
            ) {
                // The reference decoder is the single authority for U+FFFD placement and the reported offset.
                return when (policy) {
                    Utf8.Lenient -> {
                        val substituted = Utf8TextDecoder.decodeSubstituting(bytes, offset, length)
                        pos += length
                        policy.decoded(substituted)
                    }
                    Utf8.Strict, Utf8.Checked -> policy.malformedRead(Utf8TextDecoder.firstMalformedOffset(bytes, offset, length))
                    is CustomTextPolicy -> error("unreachable: handled by the caller")
                }
            }
        pos += length
        return policy.decoded(value)
    }

    // A decode needs a ByteArray (the stdlib's decoder takes nothing else): kept by the view, grown only for a larger message.
    @Suppress("NoByteArrayInProd")
    private fun staged(length: Int): ByteArray {
        if (length > MAX_STAGING) return ByteArray(length)
        if (staging.size < length) staging = ByteArray(maxOf(length, MIN_STAGING))
        return staging
    }

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)

    override fun toString(): String = if (live) "ReadView($pos..$lim of $size)" else "ReadView(over)"

    private companion object {
        @Suppress("NoByteArrayInProd") // the empty array a view holds until it first decodes text
        val NO_STAGING = ByteArray(0)
        const val MIN_STAGING = 256
        const val MAX_STAGING = 256 * 1024
    }
}

/** A slice taken from a [ReadView]: it reads the base's bytes only for the scope it was taken in, then throws [ViewGone]. */
internal class ReadViewSlice(
    private val view: ReadView,
    private val lease: Int,
    private val bytes: ReadBuffer,
) : CheckedView() {
    override fun live(): ReadBuffer {
        if (!view.isLent(lease)) throw ViewGone()
        return bytes
    }

    override fun pins(): AtomicInt = view.pins()

    override fun sliceOf(inner: ReadBuffer): ReadBuffer = ReadViewSlice(view, lease, inner)

    override fun toString(): String = if (view.isLent(lease)) "ReadViewSlice(${bytes.remaining()} bytes)" else "ReadViewSlice(over)"
}
