package com.ditchoom.buffer

// The bulk compare, search, fill and mask of a buffer, whatever memory holds it. A platform whose memory is reachable by
// address (native memory, or a heap array it can pin) runs them over raw memory in one pass (memcmp, memchr, memset, SIMD);
// every other platform, and a buffer whose bytes are not reachable, takes the shared word-wise body (`…Common`). One
// dispatch per call, so a memory kind added later gets the fast path by exposing its memory, not by copying an override.

internal expect fun ReadBuffer.contentEqualsPlatform(other: ReadBuffer): Boolean

internal expect fun ReadBuffer.mismatchPlatform(other: ReadBuffer): Int

internal expect fun ReadBuffer.indexOfBytePlatform(byte: Byte): Int

internal expect fun ReadBuffer.regionEqualsPlatform(
    thisOffset: Int,
    other: ReadBuffer,
    otherOffset: Int,
    length: Int,
): Boolean

internal expect fun WriteBuffer.fillPlatform(value: Byte): WriteBuffer

internal expect fun ReadWriteBuffer.xorMaskPlatform(
    mask: Int,
    maskOffset: Int,
)

internal fun ReadBuffer.contentEqualsCommon(other: ReadBuffer): Boolean {
    if (remaining() != other.remaining()) return false
    val size = remaining()
    if (size == 0) return true

    // Reads cover [position, position+size) on both buffers (size == remaining), so every access
    // is provably in-bounds — use the unchecked accessors to skip per-element checks on non-JIT
    // backends (see getUnchecked).
    return bulkCompareEquals(
        thisPos = position(),
        otherPos = other.position(),
        length = size,
        getLong = { getLongUnchecked(it) },
        otherGetLong = { other.getLongUnchecked(it) },
        getByte = { getUnchecked(it) },
        otherGetByte = { other.getUnchecked(it) },
    )
}

internal fun ReadBuffer.mismatchCommon(other: ReadBuffer): Int {
    val thisRemaining = remaining()
    val otherRemaining = other.remaining()
    val minLength = minOf(thisRemaining, otherRemaining)

    if (minLength == 0) {
        return if (thisRemaining != otherRemaining) 0 else -1
    }

    // minLength <= remaining on both buffers, so all reads are in-bounds — unchecked accessors
    // skip per-element checks on non-JIT backends (see getUnchecked).
    return bulkMismatch(
        thisPos = position(),
        otherPos = other.position(),
        minLength = minLength,
        thisRemaining = thisRemaining,
        otherRemaining = otherRemaining,
        getLong = { getLongUnchecked(it) },
        otherGetLong = { other.getLongUnchecked(it) },
        getByte = { getUnchecked(it) },
        otherGetByte = { other.getUnchecked(it) },
    )
}

internal fun ReadBuffer.indexOfByteCommon(byte: Byte): Int =
    bulkIndexOf(
        startPos = position(),
        length = remaining(),
        byte = byte,
        getLong = { getLong(it) },
        getByte = { get(it) },
    )

internal fun ReadBuffer.regionEqualsCommon(
    thisOffset: Int,
    other: ReadBuffer,
    otherOffset: Int,
    length: Int,
): Boolean =
    bulkCompareEquals(
        thisPos = thisOffset,
        otherPos = otherOffset,
        length = length,
        getLong = { getLongUnchecked(it) },
        otherGetLong = { other.getLongUnchecked(it) },
        getByte = { getUnchecked(it) },
        otherGetByte = { other.getUnchecked(it) },
    )

internal fun WriteBuffer.fillCommon(value: Byte): WriteBuffer {
    val count = remaining()
    if (count == 0) return this

    // Create a Long with the byte repeated 8 times for bulk writing
    val b = value.toLong() and BufferConstants.BYTE_MASK.toLong()
    val longValue = b * BufferConstants.BYTE_BROADCAST

    // Write 8 bytes at a time
    var left = count
    while (left >= Long.SIZE_BYTES) {
        writeLong(longValue)
        left -= Long.SIZE_BYTES
    }

    // Write remaining bytes
    while (left > 0) {
        writeByte(value)
        left--
    }
    return this
}

internal fun ReadWriteBuffer.xorMaskCommon(
    mask: Int,
    maskOffset: Int,
) {
    if (mask == 0) return
    val pos = position()
    val size = limit() - pos
    if (size == 0) return

    // The mask Int is big-endian (byte 0 = MSB). Rotated so that the byte for the first position of the range is byte 0, the same
    // four bytes repeat every 4 positions, hence every word of 8 gets the same pattern.
    val shift = (maskOffset and 3) * Byte.SIZE_BITS
    val rotated = if (shift == 0) mask else (mask shl shift) or (mask ushr (Int.SIZE_BITS - shift))
    val half = rotated.toLong() and BufferConstants.INT_MASK
    val pattern = (half shl Int.SIZE_BITS) or half // bytes r0 r1 r2 r3 r0 r1 r2 r3, first byte most significant
    val word = if (byteOrder == ByteOrder.BIG_ENDIAN) pattern else pattern.reverseBytes()

    val words = wholeWords(size, Long.SIZE_BYTES)
    var i = 0
    while (i < words) {
        set(pos + i, getLongUnchecked(pos + i) xor word)
        i += Long.SIZE_BYTES
    }
    // At most 7 bytes are left, and i is a multiple of 8, so the byte for position i is byte (i and 3) of the pattern.
    while (i < size) {
        val maskByte = (rotated ushr (BufferConstants.BYTE_3_SHIFT - (i and 3) * Byte.SIZE_BITS)).toByte()
        set(pos + i, (get(pos + i).toInt() xor maskByte.toInt()).toByte())
        i++
    }
}
