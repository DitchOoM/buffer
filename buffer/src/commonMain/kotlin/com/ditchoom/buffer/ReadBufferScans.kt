package com.ditchoom.buffer

// Scans and transforms some platforms run natively (C over raw pointers, NIO bulk reads). They are
// extensions so a binary that never calls one links none of it; each dispatches once to its
// platform's body (`…Platform`), which falls back to the common body (`…Common`) for other buffers.

/**
 * Fast 64-bit content digest over the absolute byte range `[offset, offset + length)`.
 *
 * FNV-1a-64, mixing whole 8-byte words then the byte tail. Intended for hash-table bucketing where
 * collisions are resolved by an explicit [regionEquals]. The value is consistent across buffers
 * sharing the same [byteOrder]; it does not change [position]. Native backends override this to run
 * the whole digest in C with raw pointer arithmetic (no per-element pointer materialization).
 */
fun ReadBuffer.hashRange(
    offset: Int,
    length: Int,
): Long {
    requireRange(offset, length)
    return hashRangePlatform(offset, length)
}

/**
 * Hex-encodes the absolute source range `[offset, offset + length)` into [dest], writing
 * `2 * length` ASCII hex bytes (high nibble first) at [dest]'s current position and advancing it.
 * Does not change this buffer's [position].
 *
 * "Zero-copy": the bytes flow straight from this buffer into [dest] with no intermediate
 * `String`/`ByteArray`. Native backends override this to run the whole transform in C over raw
 * pointers when [dest] is also native memory (see `buf_hex_encode`).
 *
 * @param dest destination buffer that receives the ASCII hex bytes
 * @param offset absolute index of the first source byte
 * @param length number of source bytes to encode
 * @param upperCase emit 'A'-'F' instead of 'a'-'f'
 */
fun ReadBuffer.encodeHexInto(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    upperCase: Boolean = false,
) {
    requireRange(offset, length)
    encodeHexIntoPlatform(dest, offset, length, upperCase)
}

/**
 * Hex-decodes the absolute source range `[offset, offset + length)` (an even count of ASCII hex
 * bytes) into [dest], writing `length / 2` decoded bytes at [dest]'s current position and advancing
 * it. Does not change this buffer's [position].
 *
 * Native backends override this to run the whole transform in C over raw pointers when [dest] is
 * also native memory (see `buf_hex_decode`).
 *
 * @param dest destination buffer that receives the decoded bytes
 * @param offset absolute index of the first source hex byte
 * @param length number of source hex bytes (must be even)
 * @throws IllegalArgumentException if [length] is odd or a source byte is not a hex digit.
 */
fun ReadBuffer.decodeHexInto(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    requireRange(offset, length)
    decodeHexIntoPlatform(dest, offset, length)
}

/**
 * Base64-encodes the absolute source range `[offset, offset + length)` (RFC 4648) into [dest] at
 * [dest]'s current position, advancing it by the encoded length. Does not change this buffer's
 * [position].
 *
 * Native backends override this to run the whole transform in C over raw pointers when [dest] is
 * also native memory (see `buf_base64_encode`).
 *
 * @param dest destination buffer that receives the ASCII Base64 bytes
 * @param offset absolute index of the first source byte
 * @param length number of source bytes to encode
 * @param urlSafe use the URL-safe alphabet ('-' '_') instead of the standard one ('+' '/')
 * @param padded append '=' padding so the output length is a multiple of 4
 * @param lineLength when positive, break the output into lines of this many characters (a multiple of
 *   4: 64 for PEM, 76 for MIME) with [lineSeparator] between them, none after the last line; 0 (the
 *   default) writes one unbroken run. Each line is encoded by the same fast path as the unbroken form.
 * @param lineSeparator the ASCII text between lines; only used when [lineLength] is positive
 * @throws IllegalArgumentException if [lineLength] is negative or not a multiple of 4, or [lineSeparator]
 *   is empty or not ASCII.
 * @throws BufferOverflowException if [dest] cannot take the whole output (see [base64EncodedLength]);
 *   nothing is written.
 */
fun ReadBuffer.encodeBase64Into(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    urlSafe: Boolean = false,
    padded: Boolean = true,
    lineLength: Int = 0,
    lineSeparator: CharSequence = DEFAULT_LINE_SEPARATOR,
) {
    requireRange(offset, length)
    if (lineLength == 0) {
        encodeBase64IntoPlatform(dest, offset, length, urlSafe, padded)
        return
    }
    encodeBase64WrappedInto(dest, offset, length, urlSafe, padded, lineLength, lineSeparator)
}

/**
 * Base64-decodes the absolute source range `[offset, offset + length)` into [dest] at [dest]'s
 * current position, advancing it by the decoded length. Accepts both the standard and URL-safe
 * alphabets and tolerates missing padding. Does not change this buffer's [position].
 *
 * Native backends override this to run the whole transform in C over raw pointers when [dest] is
 * also native memory (see `buf_base64_decode`).
 *
 * @param dest destination buffer that receives the decoded bytes
 * @param offset absolute index of the first source Base64 byte
 * @param length number of source Base64 bytes
 * @throws IllegalArgumentException if a source byte is not a Base64 digit, or the padding or length is malformed
 *   (`Zg=`, `Zm9v=`, `Zg==Zg==`, `Z`): RFC 4648 s3.3 requires those to be rejected.
 */
fun ReadBuffer.decodeBase64Into(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    requireRange(offset, length)
    decodeBase64IntoPlatform(dest, offset, length)
}

/**
 * Finds the first occurrence of a Short value within this buffer.
 *
 * Searches for the 2-byte representation of [value] using the buffer's byte order.
 *
 * @param value The Short value to search for
 * @param aligned If true, only searches at 2-byte aligned positions from current position.
 *        This enables SIMD auto-vectorization on native platforms. Use when values were
 *        written with writeShort() or when data is known to be 2-byte aligned.
 * @return The relative index where the value starts (relative to current position),
 *         or -1 if not found
 */
fun ReadBuffer.indexOf(
    value: Short,
    aligned: Boolean = false,
): Int = indexOfShortPlatform(value, aligned)

/**
 * Finds the first occurrence of an Int value within this buffer.
 *
 * Searches for the 4-byte representation of [value] using the buffer's byte order.
 *
 * @param value The Int value to search for
 * @param aligned If true, only searches at 4-byte aligned positions from current position.
 *        This enables SIMD auto-vectorization on native platforms. Use when values were
 *        written with writeInt() or when data is known to be 4-byte aligned.
 * @return The relative index where the value starts (relative to current position),
 *         or -1 if not found
 */
fun ReadBuffer.indexOf(
    value: Int,
    aligned: Boolean = false,
): Int = indexOfIntPlatform(value, aligned)

/**
 * Finds the first occurrence of a Long value within this buffer.
 *
 * Searches for the 8-byte representation of [value] using the buffer's byte order.
 *
 * @param value The Long value to search for
 * @param aligned If true, only searches at 8-byte aligned positions from current position.
 *        This enables SIMD auto-vectorization on native platforms. Use when values were
 *        written with writeLong() or when data is known to be 8-byte aligned.
 * @return The relative index where the value starts (relative to current position),
 *         or -1 if not found
 */
fun ReadBuffer.indexOf(
    value: Long,
    aligned: Boolean = false,
): Int = indexOfLongPlatform(value, aligned)

internal expect fun ReadBuffer.hashRangePlatform(
    offset: Int,
    length: Int,
): Long

internal expect fun ReadBuffer.encodeHexIntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    upperCase: Boolean,
)

internal expect fun ReadBuffer.decodeHexIntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
)

internal expect fun ReadBuffer.encodeBase64IntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    urlSafe: Boolean,
    padded: Boolean,
)

internal expect fun ReadBuffer.decodeBase64IntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
)

internal expect fun ReadBuffer.indexOfShortPlatform(
    value: Short,
    aligned: Boolean,
): Int

internal expect fun ReadBuffer.indexOfIntPlatform(
    value: Int,
    aligned: Boolean,
): Int

internal expect fun ReadBuffer.indexOfLongPlatform(
    value: Long,
    aligned: Boolean,
): Int

internal fun ReadBuffer.hashRangeCommon(
    offset: Int,
    length: Int,
): Long = fnv1aHashRange(FNV64_OFFSET_BASIS, offset, length, { getLongUnchecked(it) }, { getUnchecked(it) })

internal fun ReadBuffer.encodeHexIntoCommon(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    upperCase: Boolean,
) {
    encodeHexCommon(offset, length, upperCase, dest)
}

internal fun ReadBuffer.decodeHexIntoCommon(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    decodeHexFallback(offset, length, { getUnchecked(it) }, { dest.writeByte(it) })
}

internal fun ReadBuffer.encodeBase64IntoCommon(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    urlSafe: Boolean,
    padded: Boolean,
) {
    encodeBase64Common(offset, length, urlSafe, padded, dest)
}

internal fun ReadBuffer.decodeBase64IntoCommon(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    decodeBase64Fallback(offset, length, { getUnchecked(it) }, { dest.writeByte(it) })
}

/**
 * The first start (relative to the position) at which a [width]-byte value begins, for a search that may start at any byte. The scan
 * moves a word of 8 bytes a turn looking for the value's first byte ([bulkIndexOf]), and only a hit is compared as a whole value with
 * [matches]; a start-by-start `getInt(pos + i) == value` reads the buffer once a byte, which on a 64 KiB range is eight times the reads.
 */
private inline fun ReadBuffer.indexOfUnaligned(
    width: Int,
    firstByte: Byte,
    matches: (Int) -> Boolean,
): Int {
    val size = remaining()
    if (size < width) return -1
    val pos = position()
    val starts = size - width + 1 // the number of positions where the value fits
    var from = 0
    while (from < starts) {
        val hit = bulkIndexOf(pos + from, starts - from, firstByte, { getLong(it) }, { get(it) })
        if (hit < 0) return -1
        val at = from + hit
        if (matches(pos + at)) return at
        from = at + 1
    }
    return -1
}

/** "Not found" in fewer bytes than the value has. A view whose time is over is refused here as well, though nothing would be read. */
internal fun ReadBuffer.tooShort(): Int {
    unwrapFully()
    return -1
}

internal fun ReadBuffer.indexOfShortCommon(
    value: Short,
    aligned: Boolean,
): Int {
    val size = remaining()
    if (size < Short.SIZE_BYTES) return tooShort()

    val pos = position()
    if (!aligned) {
        val first = if (byteOrder == ByteOrder.BIG_ENDIAN) (value.toInt() ushr Byte.SIZE_BITS).toByte() else value.toByte()
        return indexOfUnaligned(Short.SIZE_BYTES, first) { getShort(it) == value }
    }
    val searchLimit = size - (Short.SIZE_BYTES - 1)
    for (i in 0 until searchLimit step Short.SIZE_BYTES) {
        if (getShort(pos + i) == value) {
            return i
        }
    }
    return -1
}

internal fun ReadBuffer.indexOfIntCommon(
    value: Int,
    aligned: Boolean,
): Int {
    val size = remaining()
    if (size < Int.SIZE_BYTES) return tooShort()

    val pos = position()
    if (!aligned) {
        val first = if (byteOrder == ByteOrder.BIG_ENDIAN) (value ushr (Int.SIZE_BITS - Byte.SIZE_BITS)).toByte() else value.toByte()
        return indexOfUnaligned(Int.SIZE_BYTES, first) { getInt(it) == value }
    }
    val searchLimit = size - (Int.SIZE_BYTES - 1)
    for (i in 0 until searchLimit step Int.SIZE_BYTES) {
        if (getInt(pos + i) == value) {
            return i
        }
    }
    return -1
}

internal fun ReadBuffer.indexOfLongCommon(
    value: Long,
    aligned: Boolean,
): Int {
    val size = remaining()
    if (size < Long.SIZE_BYTES) return tooShort()

    val pos = position()
    if (!aligned) {
        val first = if (byteOrder == ByteOrder.BIG_ENDIAN) (value ushr (Long.SIZE_BITS - Byte.SIZE_BITS)).toByte() else value.toByte()
        return indexOfUnaligned(Long.SIZE_BYTES, first) { getLong(it) == value }
    }
    val searchLimit = size - (Long.SIZE_BYTES - 1)
    for (i in 0 until searchLimit step Long.SIZE_BYTES) {
        if (getLong(pos + i) == value) {
            return i
        }
    }
    return -1
}
