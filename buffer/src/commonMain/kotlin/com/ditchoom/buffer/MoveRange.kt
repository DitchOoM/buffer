@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

/**
 * The shared body of [ReadWriteBuffer.moveWithin]: checks both ranges as a whole, then moves `length`
 * bytes from [from] to [to] inside this buffer with `memmove` semantics (the ranges may overlap).
 * Positions and limit are untouched. A buffer with a backing array moves with one overlap-safe array copy;
 * any other buffer moves through absolute reads and writes, eight bytes at a time, walking the direction
 * that cannot clobber bytes not yet moved. Nothing is allocated, and nothing relies on `ByteBuffer.compact`,
 * which throws on the array-less direct buffers Android's runtime hands out.
 */
internal fun ReadWriteBuffer.moveRange(
    from: Int,
    to: Int,
    length: Int,
) {
    checkMoveRange(from, to, length)
    if (length == 0 || from == to) return
    val managed = managedMemoryAccess
    if (managed != null) {
        val array = managed.backingArray
        val base = managed.arrayOffset
        array.copyInto(array, base + to, base + from, base + from + length)
        return
    }
    moveNativeOrByIndex(from, to, length)
}

/** Both ranges of a move, checked as a whole inside `[0, limit())`: the source underflows, the destination overflows. */
internal fun ReadWriteBuffer.checkMoveRange(
    from: Int,
    to: Int,
    length: Int,
) {
    val limit = limit()
    if (!rangeFits(from, length, limit)) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot move $length byte(s) from index $from (limit=$limit)",
        )
    }
    if (!rangeFits(to, length, limit)) {
        throw BufferOverflowException(
            "Buffer overflow: cannot move $length byte(s) to index $to (limit=$limit)",
        )
    }
}

private fun ReadWriteBuffer.moveNativeOrByIndex(
    from: Int,
    to: Int,
    length: Int,
) {
    val native = nativeMemoryAccess
    if (native != null && moveNativeMemory(native.nativeAddress + from, native.nativeAddress + to, length)) return
    moveByIndex(from, to, length)
}

/** The fallback for any buffer: absolute 8-byte words, then the tail, in the direction that is safe for the overlap. */
private fun ReadWriteBuffer.moveByIndex(
    from: Int,
    to: Int,
    length: Int,
) {
    if (to < from) {
        var done = 0
        while (length - done >= Long.SIZE_BYTES) {
            set(to + done, getLong(from + done))
            done += Long.SIZE_BYTES
        }
        while (done < length) {
            set(to + done, get(from + done))
            done++
        }
    } else {
        var left = length
        while (left >= Long.SIZE_BYTES) {
            left -= Long.SIZE_BYTES
            set(to + left, getLong(from + left))
        }
        while (left > 0) {
            left--
            set(to + left, get(from + left))
        }
    }
}

/**
 * `memmove` between two native addresses where the platform has one worth using; false when it has none,
 * and the caller moves by index. The addresses are valid for `size` bytes (the caller checked the ranges).
 */
internal expect fun moveNativeMemory(
    srcAddress: Long,
    dstAddress: Long,
    size: Int,
): Boolean
