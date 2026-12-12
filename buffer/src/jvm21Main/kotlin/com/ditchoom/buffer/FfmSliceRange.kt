package com.ditchoom.buffer

/**
 * The range check of [ReadBuffer.slice] (absolute range): `[offset, offset + length)` inside `[0, limit())`.
 * The jvm21 tier is its own compilation, so it cannot reach the common module's internal check.
 */
internal fun ReadBuffer.checkSliceRange(
    offset: Int,
    length: Int,
) {
    if (offset < 0 || length < 0 || offset > limit() - length) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot slice $length byte(s) at index $offset (limit=${limit()})",
        )
    }
}
