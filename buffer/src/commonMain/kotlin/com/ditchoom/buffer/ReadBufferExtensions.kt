package com.ditchoom.buffer

// Derived reads: built only from ReadBuffer's members, so they live outside the interface. A caller
// that never names one links none of it (K/N keeps every virtual member of an instantiated class).

private const val CR: Byte = '\r'.code.toByte()
private const val LF: Byte = '\n'.code.toByte()

/**
 * Reads [size] bytes as a **zero-copy view** and advances position. The
 * returned buffer shares storage with this buffer; the aliasing contract
 * of [slice] applies — must not outlive this buffer's scope.
 *
 * For consumer-bound bytes that need to outlive the decode scope, use
 * [copyToByteArray] or `factory.allocate(size).write(this)`.
 *
 * @param size Number of bytes to read
 * @return A zero-copy ReadBuffer view of the bytes, or [ReadBuffer.EMPTY_BUFFER] if size < 1
 */
fun ReadBuffer.readBytes(size: Int): ReadBuffer {
    if (size < 1) {
        return ReadBuffer.EMPTY_BUFFER
    }
    val oldLimit = limit()
    val oldPosition = position()
    setLimit(position() + size)
    val bytes = slice()
    position(oldPosition + size)
    setLimit(oldLimit)
    return bytes
}

/**
 * Reads [size] bytes into a **new, independently-allocated** ByteArray and
 * advances position. The returned ByteArray does not share storage with
 * this buffer; mutations to the buffer or its underlying pool after this
 * call do not affect the returned ByteArray. Safe to outlive this buffer's
 * scope.
 *
 * Use this primitive at the consumer boundary when the caller wants to
 * hold bytes past the decoding scope. The verb `copy` in the name signals
 * the cost — there is no way to convey raw bytes across the scope without
 * copying, on the platforms that matter.
 *
 * For zero-copy access during the decode call itself (no consumer
 * escape), prefer [slice] / [readBytes] (zero-copy views — see those
 * methods for the aliasing contract) or `toNativeData()` (zero-copy
 * native handle). For scratch-array reuse, see [readInto].
 *
 * @param size Number of bytes to read
 * @return A new independently-allocated ByteArray containing the bytes
 */
fun ReadBuffer.copyToByteArray(size: Int): ByteArray {
    val dst = ByteArray(size)
    readInto(dst, 0, size)
    return dst
}

/**
 * Reads a single byte as unsigned (0-255) and advances position by 1.
 */
@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readUnsignedByte(): UByte = readByte().toUByte()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readUByte(): UByte = readUnsignedByte()

/**
 * Gets a byte as unsigned at the specified index without changing position.
 */
@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.getUnsignedByte(index: Int): UByte = get(index).toUByte()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readUnsignedShort(): UShort = readShort().toUShort()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readUShort(): UShort = readUnsignedShort()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.getUnsignedShort(index: Int): UShort = getShort(index).toUShort()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readUnsignedInt(): UInt = readInt().toUInt()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readUInt(): UInt = readUnsignedInt()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.getUnsignedInt(index: Int): UInt = getInt(index).toUInt()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readUnsignedLong(): ULong = readLong().toULong()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.readULong(): ULong = readUnsignedLong()

@Suppress("NOTHING_TO_INLINE")
inline fun ReadBuffer.getUnsignedLong(index: Int): ULong = getLong(index).toULong()

/**
 * Reads a line of text from the buffer, handling all common line endings:
 * - `\n` (Unix/Linux/macOS)
 * - `\r\n` (Windows)
 * - `\r` (Classic Mac)
 *
 * The line ending characters are consumed but not included in the result.
 * The line is decoded as UTF-8.
 *
 * This implementation uses bulk search operations (indexOf) for better performance
 * on long lines compared to byte-by-byte scanning.
 */
fun ReadBuffer.readLine(): CharSequence {
    if (remaining() == 0) return ""

    val startPos = position()

    // Use bulk search to find line endings (much faster than byte-by-byte)
    val crIndex = indexOf(CR) // Relative to current position
    val lfIndex = indexOf(LF) // Relative to current position

    // Determine content length and line ending size
    val (contentLength, lineEndingSize) =
        when {
            crIndex == -1 && lfIndex == -1 -> {
                // No line ending - read to end of buffer
                remaining() to 0
            }
            crIndex == -1 -> {
                // Only \n found
                lfIndex to 1
            }
            lfIndex == -1 -> {
                // Only \r found
                crIndex to 1
            }
            lfIndex < crIndex -> {
                // \n comes first
                lfIndex to 1
            }
            else -> {
                // \r comes first (crIndex <= lfIndex)
                // Check if followed immediately by \n (CRLF)
                if (lfIndex == crIndex + 1) {
                    crIndex to 2 // \r\n
                } else {
                    crIndex to 1 // Just \r
                }
            }
        }

    val result = readString(contentLength, Charset.UTF8)
    position(startPos + contentLength + lineEndingSize)
    return result
}

/**
 * Reads a number of variable byte size (1-8 bytes) and advances position.
 *
 * Useful for protocols with variable-width integers or reading
 * partial values (e.g., 3-byte or 5-byte integers).
 *
 * @param numberOfBytes Number of bytes to read (1-8)
 * @return The value as a Long, with bytes interpreted according to [byteOrder]
 * @throws IllegalStateException if numberOfBytes is not in 1..8
 */
fun ReadBuffer.readNumberWithByteSize(numberOfBytes: Int): Long {
    check(numberOfBytes in 1..Long.SIZE_BYTES) { "byte size out of range" }
    // Decompose into bulk reads (readLong/readInt/readShort/readByte) instead of N readByte() calls.
    // E.g. 7 bytes → readInt(4) + readShort(2) + readByte(1), 3 calls instead of 7.
    var result = 0L
    var remaining = numberOfBytes
    if (byteOrder == ByteOrder.BIG_ENDIAN) {
        if (remaining >= Long.SIZE_BYTES) {
            return readLong()
        }
        if (remaining >= Int.SIZE_BYTES) {
            val intShift = (remaining - Int.SIZE_BYTES) * Byte.SIZE_BITS
            result = readInt().toLong() and BufferConstants.INT_MASK shl intShift
            remaining -= Int.SIZE_BYTES
        }
        if (remaining >= Short.SIZE_BYTES) {
            val shortShift = (remaining - Short.SIZE_BYTES) * Byte.SIZE_BITS
            val shortValue = readShort().toLong() and BufferConstants.SHORT_MASK.toLong()
            result = result or (shortValue shl shortShift)
            remaining -= Short.SIZE_BYTES
        }
        if (remaining >= 1) {
            result = result or (readByte().toLong() and BufferConstants.BYTE_MASK.toLong())
        }
    } else {
        var shift = 0
        if (remaining >= Long.SIZE_BYTES) {
            return readLong()
        }
        if (remaining >= Int.SIZE_BYTES) {
            result = readInt().toLong() and BufferConstants.INT_MASK
            shift = Int.SIZE_BITS
            remaining -= Int.SIZE_BYTES
        }
        if (remaining >= Short.SIZE_BYTES) {
            result = result or (readShort().toLong() and BufferConstants.SHORT_MASK.toLong() shl shift)
            shift += Short.SIZE_BITS
            remaining -= Short.SIZE_BYTES
        }
        if (remaining >= 1) {
            result = result or (readByte().toLong() and BufferConstants.BYTE_MASK.toLong() shl shift)
        }
    }
    return result
}

/**
 * Gets a number of variable byte size at the specified index without changing position.
 *
 * @param startIndex The absolute byte index to start reading from
 * @param numberOfBytes Number of bytes to read (1-8)
 * @return The value as a Long, with bytes interpreted according to [byteOrder]
 * @throws IllegalStateException if numberOfBytes is not in 1..8
 */
fun ReadBuffer.getNumberWithStartIndexAndByteSize(
    startIndex: Int,
    numberOfBytes: Int,
): Long {
    check(numberOfBytes in 1..Long.SIZE_BYTES) { "byte size out of range" }
    val savedPos = position()
    position(startIndex)
    val result = readNumberWithByteSize(numberOfBytes)
    position(savedPos)
    return result
}

/**
 * Finds the first occurrence of a byte sequence within this buffer.
 *
 * Uses optimized bulk search (8 bytes at a time) for the first byte,
 * then bulk Long comparisons for verifying matches.
 *
 * @param needle The byte sequence to search for
 * @return The relative index where needle starts (relative to current position),
 *         or -1 if not found
 */
fun ReadBuffer.indexOf(needle: ReadBuffer): Int {
    val needleSize = needle.remaining()
    if (needleSize == 0) return 0
    if (needleSize > remaining()) return -1

    // For single byte, delegate to optimized indexOf(Byte)
    if (needleSize == 1) {
        return indexOf(needle.get(needle.position()))
    }

    val firstByte = needle.get(needle.position())
    val thisPos = position()
    val needlePos = needle.position()
    var searchOffset = 0
    val maxSearchOffset = remaining() - needleSize

    while (searchOffset <= maxSearchOffset) {
        // Use optimized bulk search for first byte
        val sliceRemaining = remaining() - searchOffset
        val firstByteIndex =
            bulkIndexOf(
                startPos = thisPos + searchOffset,
                length = sliceRemaining - needleSize + 1,
                byte = firstByte,
                getLong = { getLong(it) },
                getByte = { get(it) },
            )

        if (firstByteIndex == -1) return -1

        val candidatePos = searchOffset + firstByteIndex

        // Verify match using bulk Long comparisons
        val matches =
            bulkCompareEquals(
                thisPos = thisPos + candidatePos,
                otherPos = needlePos,
                length = needleSize,
                getLong = { getLong(it) },
                otherGetLong = { needle.getLong(it) },
                getByte = { get(it) },
                otherGetByte = { needle.get(it) },
            )

        if (matches) {
            return candidatePos
        }

        // Move past this candidate
        searchOffset = candidatePos + 1
    }
    return -1
}

/**
 * Finds the first occurrence of a string within this buffer.
 *
 * Encodes the string using the specified charset and searches for the resulting bytes.
 *
 * @param text The string to search for
 * @param charset The charset to use for encoding (default: UTF-8)
 * @return The relative index where the string starts (relative to current position),
 *         or -1 if not found
 */
fun ReadBuffer.indexOf(
    text: CharSequence,
    charset: Charset = Charset.UTF8,
): Int {
    if (text.isEmpty()) return 0

    // Encode the string to bytes
    val needle = BufferFactory.Default.allocate(text.length * 4) // Max 4 bytes per char in UTF-8
    return try {
        needle.writeString(text, charset)
        needle.resetForRead()
        indexOf(needle)
    } finally {
        // The needle may be an owning native buffer (large Android / Linux Default
        // allocations); a no-op on GC-managed buffers. writeString can throw
        // (unsupported charsets on some platforms), so it must be inside the try.
        needle.freeNativeMemory()
    }
}

/**
 * Reads [count] shorts from the buffer and advances position by `count * 2`.
 *
 * Uses the buffer's byte order for each short value.
 * Optimized implementations may process pairs of shorts as ints for better performance.
 *
 * @param count The number of shorts to read
 * @return A ShortArray containing the read values
 */
fun ReadBuffer.readShorts(count: Int): ShortArray {
    val result = ShortArray(count)
    readShorts(result, 0, count)
    return result
}

/**
 * Reads shorts into the destination array.
 *
 * @param dest The destination short array
 * @param offset Starting index in the destination array
 * @param length Number of shorts to read
 * @return This buffer for chaining
 */
fun ReadBuffer.readShorts(
    dest: ShortArray,
    offset: Int = 0,
    length: Int = dest.size - offset,
) {
    for (i in offset until offset + length) {
        dest[i] = readShort()
    }
}

/**
 * Reads [count] ints from the buffer and advances position by `count * 4`.
 *
 * Uses the buffer's byte order for each int value.
 * Optimized implementations may process pairs of ints as longs for ~3x better performance
 * when byte swapping is required.
 *
 * @param count The number of ints to read
 * @return An IntArray containing the read values
 */
fun ReadBuffer.readInts(count: Int): IntArray {
    val result = IntArray(count)
    readInts(result, 0, count)
    return result
}

/**
 * Reads ints into the destination array.
 *
 * @param dest The destination int array
 * @param offset Starting index in the destination array
 * @param length Number of ints to read
 */
fun ReadBuffer.readInts(
    dest: IntArray,
    offset: Int = 0,
    length: Int = dest.size - offset,
) {
    for (i in offset until offset + length) {
        dest[i] = readInt()
    }
}

/**
 * Reads [count] longs from the buffer and advances position by `count * 8`.
 *
 * Uses the buffer's byte order for each long value.
 *
 * @param count The number of longs to read
 * @return A LongArray containing the read values
 */
fun ReadBuffer.readLongs(count: Int): LongArray {
    val result = LongArray(count)
    readLongs(result, 0, count)
    return result
}

/**
 * Reads longs into the destination array.
 *
 * @param dest The destination long array
 * @param offset Starting index in the destination array
 * @param length Number of longs to read
 */
fun ReadBuffer.readLongs(
    dest: LongArray,
    offset: Int = 0,
    length: Int = dest.size - offset,
) {
    for (i in offset until offset + length) {
        dest[i] = readLong()
    }
}

/**
 * Reads [count] floats from the buffer and advances position by `count * 4`.
 *
 * @param count The number of floats to read
 * @return A FloatArray containing the read values
 */
fun ReadBuffer.readFloats(count: Int): FloatArray {
    val result = FloatArray(count)
    readFloats(result, 0, count)
    return result
}

/**
 * Reads floats into the destination array.
 *
 * @param dest The destination float array
 * @param offset Starting index in the destination array
 * @param length Number of floats to read
 */
fun ReadBuffer.readFloats(
    dest: FloatArray,
    offset: Int = 0,
    length: Int = dest.size - offset,
) {
    for (i in offset until offset + length) {
        dest[i] = readFloat()
    }
}

/**
 * Reads [count] doubles from the buffer and advances position by `count * 8`.
 *
 * @param count The number of doubles to read
 * @return A DoubleArray containing the read values
 */
fun ReadBuffer.readDoubles(count: Int): DoubleArray {
    val result = DoubleArray(count)
    readDoubles(result, 0, count)
    return result
}

/**
 * Reads doubles into the destination array.
 *
 * @param dest The destination double array
 * @param offset Starting index in the destination array
 * @param length Number of doubles to read
 */
fun ReadBuffer.readDoubles(
    dest: DoubleArray,
    offset: Int = 0,
    length: Int = dest.size - offset,
) {
    for (i in offset until offset + length) {
        dest[i] = readDouble()
    }
}

