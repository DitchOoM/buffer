@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

/**
 * Whether `[offset, offset + length)` lies inside `[0, limit)`: the one range check of this library. A negative [offset] or [length], and
 * every pair that does not fit, is refused; nothing is added up, so there is no sum to overflow. scripts/RangeCheck.java keeps
 * production sources to this form.
 */
@InternalBufferApi
fun rangeFits(
    offset: Int,
    length: Int,
    limit: Int,
): Boolean = offset >= 0 && length >= 0 && offset <= limit - length

/** Checks that a relative read of [needed] bytes at [position] stays inside [limit]. */
internal fun checkReadable(
    position: Int,
    needed: Int,
    limit: Int,
) {
    if (!rangeFits(position, needed, limit)) {
        throw BufferUnderflowException("read of $needed byte(s) at position $position exceeds limit $limit")
    }
}

/** Checks that an absolute read of [needed] bytes at [index] stays inside [limit]. */
internal fun checkReadIndex(
    index: Int,
    needed: Int,
    limit: Int,
) {
    if (!rangeFits(index, needed, limit)) {
        throw BufferUnderflowException("absolute read of $needed byte(s) at index $index exceeds limit $limit")
    }
}

/** Checks `[offset, offset + length)` of a caller's array, which a copy by address would not check. */
internal fun checkArrayRange(
    array: ByteArray,
    offset: Int,
    length: Int,
) {
    if (!rangeFits(offset, length, array.size)) {
        throw IndexOutOfBoundsException("$length byte(s) at index $offset are outside the array of ${array.size}")
    }
}

/**
 * Checks that [bytesNeeded] bytes can be read from the current position.
 * Throws [BufferUnderflowException] if `bytesNeeded` is negative or exceeds
 * [ReadBuffer.remaining]. Used to prevent uncatchable native errors — e.g.
 * Apple's `NSData.subdataWithRange:` throws NSRangeException which crashes
 * the Kotlin/Native process before Kotlin exception handling runs.
 */
internal fun ReadBuffer.checkReadBounds(bytesNeeded: Int) {
    if (!rangeFits(position(), bytesNeeded, limit())) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot read $bytesNeeded byte(s) at position ${position()} " +
                "(limit=${limit()}, remaining=${remaining()})",
        )
    }
}

/**
 * Checks that [bytesNeeded] bytes can be written at the current position.
 * Throws [BufferOverflowException] if [bytesNeeded] is negative or `remaining() < bytesNeeded`.
 */
internal fun WriteBuffer.checkWriteBounds(bytesNeeded: Int) {
    if (bytesNeeded < 0 || remaining() < bytesNeeded) {
        throw BufferOverflowException(
            "Buffer overflow: cannot write $bytesNeeded byte(s) at position ${position()} " +
                "(limit=${limit()}, remaining=${remaining()})",
        )
    }
}

/**
 * Checks that [bytesNeeded] bytes can be written at the specified absolute [index].
 * Throws [BufferOverflowException] if the range is not inside `[0, limit())`.
 */
internal fun WriteBuffer.checkIndexBounds(
    index: Int,
    bytesNeeded: Int,
) {
    if (!rangeFits(index, bytesNeeded, limit())) {
        throw BufferOverflowException(
            "Index out of bounds: cannot write $bytesNeeded byte(s) at index $index " +
                "(limit=${limit()})",
        )
    }
}

/** A buffer's size is never negative: every other check here compares with it. */
internal fun checkCapacity(capacity: Int) = require(capacity >= 0) { "negative capacity: $capacity" }

/** Checks that a slice of [length] bytes at [offset] lies inside the [capacity] of what it is cut from. */
internal fun checkAbsoluteRange(
    offset: Int,
    length: Int,
    capacity: Int,
) = require(rangeFits(offset, length, capacity)) { "$length byte(s) at $offset are outside a buffer of $capacity" }

/**
 * Validates a proposed limit: `0 <= limit <= capacity`, in one unsigned comparison (a negative limit
 * reads as larger than any capacity). Throws [IllegalArgumentException] for a negative limit, which
 * is a caller's arithmetic bug, and [BufferOverflowException] for one past the capacity, the same
 * signal as a write past the end. On Apple/native buffers a too-large limit would otherwise let raw
 * pointer reads run past the allocation.
 */
internal fun checkLimitBounds(
    limit: Int,
    capacity: Int,
) {
    if (limit.toUInt() > capacity.toUInt()) limitOutOfBounds(limit, capacity)
}

/**
 * Validates a seek: `0 <= position <= limit`, in one unsigned comparison. Throws
 * [IllegalArgumentException] for a negative position and [BufferOverflowException] for one past the
 * limit.
 */
internal fun checkPositionBounds(
    position: Int,
    limit: Int,
) {
    if (position.toUInt() > limit.toUInt()) positionOutOfBounds(position, limit)
}

private fun limitOutOfBounds(
    limit: Int,
    capacity: Int,
): Nothing {
    require(limit >= 0) { "negative limit: $limit" }
    throw BufferOverflowException("limit $limit is past the capacity $capacity")
}

private fun positionOutOfBounds(
    position: Int,
    limit: Int,
): Nothing {
    require(position >= 0) { "negative position: $position" }
    throw BufferOverflowException("position $position is past the limit $limit")
}
