package com.ditchoom.buffer

import kotlin.jvm.JvmInline

/**
 * An absolute byte range `[offset, offset + length)` of a buffer, packed in one `Long`.
 *
 * The zero-allocation alternative to [ReadBuffer.slice]: a range is not an object (a value class over
 * a `Long`), so making, keeping and passing one allocates nothing. It does not hold the buffer; every
 * use takes the buffer back as an argument, so a range is only meaningful against the buffer (and
 * the bytes) it was read from.
 */
@JvmInline
value class ByteRange private constructor(
    private val packed: Long,
) {
    /** Absolute index of the first byte. */
    val offset: Int get() = (packed ushr Int.SIZE_BITS).toInt()

    /** Number of bytes. */
    val length: Int get() = packed.toInt()

    override fun toString(): String = "ByteRange(offset=$offset, length=$length)"

    companion object {
        /** The range `[offset, offset + length)`; both non-negative. */
        fun of(
            offset: Int,
            length: Int,
        ): ByteRange {
            require(offset >= 0 && length >= 0) { "negative range: offset=$offset length=$length" }
            return ByteRange((offset.toLong() shl Int.SIZE_BITS) or (length.toLong() and 0xFFFF_FFFFL))
        }
    }
}

/** Takes the next [size] bytes as a [ByteRange] and advances position: [readBytes] without the view object. */
fun ReadBuffer.readRange(size: Int): ByteRange {
    val start = position()
    if (size > remaining()) throw BufferUnderflowException("readRange($size) with ${remaining()} remaining")
    position(start + size)
    return ByteRange.of(start, size)
}

/** Copies [range] of [source] to this buffer's position and advances it; [source]'s position is unchanged. */
fun WriteBuffer.write(
    source: ReadBuffer,
    range: ByteRange,
) = write(source, range.offset, range.length)

/**
 * Runs [block] with this buffer narrowed to [range] (position = start, limit = end), then restores
 * position and limit: a scoped view with no object. The buffer passed to [block] is this buffer;
 * it must not escape the block.
 */
inline fun <R> ReadBuffer.withRange(
    range: ByteRange,
    block: (ReadBuffer) -> R,
): R {
    val savedPosition = position()
    val savedLimit = limit()
    setLimit(range.offset + range.length)
    position(range.offset)
    try {
        return block(this)
    } finally {
        setLimit(savedLimit)
        position(savedPosition)
    }
}
