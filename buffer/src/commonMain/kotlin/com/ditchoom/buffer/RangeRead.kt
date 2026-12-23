package com.ditchoom.buffer

/**
 * Copies `buffer[index, index + length)` into [dst] at [offset] by absolute index: the base's position and limit never move and
 * nothing is allocated. A backing array is one array copy; a platform's own bulk path is next (an absolute `ByteBuffer` copy, a
 * memcpy from a native address); a buffer neither claims is read eight bytes at a time. Bounds of [buffer] are the caller's to
 * check, bounds of [dst] are the array's.
 */
internal fun getRangeInto(
    buffer: ReadBuffer,
    index: Int,
    dst: ByteArray,
    offset: Int,
    length: Int,
) {
    if (length == 0) return
    val managed = buffer.managedMemoryAccess
    if (managed != null) {
        val from = managed.arrayOffset + index
        managed.backingArray.copyInto(dst, offset, from, from + length)
        return
    }
    if (buffer.getRangePlatform(index, dst, offset, length)) return
    var i = 0
    while (length - i >= Long.SIZE_BYTES) {
        val word = buffer.getLong(index + i)
        // Byte k of the word is index + i + k whatever the buffer's order is.
        if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) {
            for (k in 0 until Long.SIZE_BYTES) dst[offset + i + k] = (word ushr (56 - 8 * k)).toByte()
        } else {
            for (k in 0 until Long.SIZE_BYTES) dst[offset + i + k] = (word ushr (8 * k)).toByte()
        }
        i += Long.SIZE_BYTES
    }
    // per-byte: the last seven bytes, too few for a word
    while (i < length) {
        dst[offset + i] = buffer[index + i]
        i++
    }
}

/** The platform's bulk copy of `[index, index + length)` into [dst], or false when this buffer is not one the platform knows. */
internal expect fun ReadBuffer.getRangePlatform(
    index: Int,
    dst: ByteArray,
    offset: Int,
    length: Int,
): Boolean

/**
 * Strict UTF-8 of `[index, index + length)` by the platform's own decoder, without moving this buffer's position or limit, or
 * null when this buffer is not one the platform decodes by range or the bytes are ill-formed (the caller then decodes the
 * canonical way, which also reports where).
 */
internal expect fun ReadBuffer.decodeUtf8RangePlatform(
    index: Int,
    length: Int,
): String?
