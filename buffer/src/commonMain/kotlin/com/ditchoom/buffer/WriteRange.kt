@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

/**
 * Validates `[offset, offset + length)` as a readable range of this buffer by absolute index:
 * inside `[0, limit())`. Throws [BufferUnderflowException] otherwise.
 */
internal fun ReadBuffer.checkAbsoluteReadRange(
    offset: Int,
    length: Int,
) {
    if (!rangeFits(offset, length, limit())) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot read $length byte(s) at index $offset (limit=${limit()})",
        )
    }
}

/**
 * The shared body of [WriteBuffer.write] (source range): checks both sides, then copies
 * `source[sourceOffset, sourceOffset + length)` to this buffer's position without moving [source].
 * A source with a backing array goes through [WriteBuffer.writeBytes]; any other source is handed,
 * unwrapped, to [copyUnmanaged], which copies [length] bytes and advances this buffer's position.
 */
internal inline fun WriteBuffer.writeRange(
    source: ReadBuffer,
    sourceOffset: Int,
    length: Int,
    copyUnmanaged: (unwrappedSource: ReadBuffer) -> Unit,
) {
    source.checkAbsoluteReadRange(sourceOffset, length)
    checkWriteBounds(length)
    if (length == 0) return
    val managed = source.managedMemoryAccess
    if (managed != null) {
        writeBytes(managed.backingArray, managed.arrayOffset + sourceOffset, length)
    } else {
        copyUnmanaged(source.unwrapFully())
    }
}

/**
 * Copies `source[sourceOffset, sourceOffset + length)` to this buffer's position through absolute
 * reads, eight bytes at a time: the path for a source with neither a backing array nor an address
 * this buffer can copy from. Bounds are the caller's to check.
 */
internal fun WriteBuffer.copyRangeByIndex(
    source: ReadBuffer,
    sourceOffset: Int,
    length: Int,
) {
    val swap = source.byteOrder != byteOrder
    val end = sourceOffset + length
    var index = sourceOffset
    while (end - index >= Long.SIZE_BYTES) {
        val word = source.getLong(index)
        writeLong(if (swap) word.reverseBytes() else word)
        index += Long.SIZE_BYTES
    }
    // per-byte: the last seven bytes, too few for a word
    while (index < end) {
        writeByte(source[index])
        index++
    }
}

/**
 * The shared body of [WriteBuffer.set] (source range): checks both sides, then runs the buffer's own relative
 * [WriteBuffer.write] of the range with the position at [index], and puts the position back, even when the write throws.
 */
internal fun WriteBuffer.setRange(
    index: Int,
    source: ReadBuffer,
    sourceOffset: Int,
    length: Int,
) {
    source.checkAbsoluteReadRange(sourceOffset, length)
    if (!rangeFits(index, length, limit())) {
        throw BufferOverflowException(
            "Buffer overflow: cannot write $length byte(s) at index $index (limit=${limit()})",
        )
    }
    if (length == 0) return
    val resume = position()
    position(index)
    try {
        write(source, sourceOffset, length)
    } finally {
        position(resume)
    }
}
