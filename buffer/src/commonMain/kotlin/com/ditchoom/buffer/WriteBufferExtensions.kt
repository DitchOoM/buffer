package com.ditchoom.buffer

// Derived writes: built only from WriteBuffer's members, so they live outside the interface.

/**
 * Writes all bytes from the array and advances position by `bytes.size`.
 *
 * @param bytes The byte array to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeBytes(bytes: ByteArray): WriteBuffer = writeBytes(bytes, 0, bytes.size)

@Suppress("NOTHING_TO_INLINE")
inline fun WriteBuffer.writeUByte(uByte: UByte): WriteBuffer = writeByte(uByte.toByte())

@Suppress("NOTHING_TO_INLINE")
inline operator fun WriteBuffer.set(
    index: Int,
    uByte: UByte,
) = set(index, uByte.toByte())

@Suppress("NOTHING_TO_INLINE")
inline fun WriteBuffer.writeUShort(uShort: UShort): WriteBuffer = writeShort(uShort.toShort())

@Suppress("NOTHING_TO_INLINE")
inline operator fun WriteBuffer.set(
    index: Int,
    uShort: UShort,
) = set(index, uShort.toShort())

@Suppress("NOTHING_TO_INLINE")
inline fun WriteBuffer.writeUInt(uInt: UInt): WriteBuffer = writeInt(uInt.toInt())

@Suppress("NOTHING_TO_INLINE")
inline operator fun WriteBuffer.set(
    index: Int,
    uInt: UInt,
) = set(index, uInt.toInt())

/**
 * Writes a number using a variable byte size (1-8 bytes) and advances position.
 *
 * Useful for protocols with variable-width integers.
 *
 * @param number The value to write
 * @param byteSize Number of bytes to write (1-8)
 * @return This buffer for chaining
 * @throws IllegalStateException if byteSize is not in 1..8
 */
fun WriteBuffer.writeNumberOfByteSize(
    number: Long,
    byteSize: Int,
): WriteBuffer {
    check(byteSize in 1..Long.SIZE_BYTES) { "byte size out of range" }
    // Loops over literal ranges, not a progression held in a val: C1 and the interpreter allocate a
    // held IntProgression (24 B a call) that only C2's escape analysis removes.
    if (byteOrder == ByteOrder.BIG_ENDIAN) {
        for (i in byteSize - 1 downTo 0) writeByte((number shr (i * Byte.SIZE_BITS)).toByte())
    } else {
        for (i in 0 until byteSize) writeByte((number shr (i * Byte.SIZE_BITS)).toByte())
    }
    return this
}

/**
 * Sets a variable-size number at the specified index without changing position.
 *
 * @param index The absolute byte index to write to
 * @param number The value to write
 * @param byteSize Number of bytes to write (1-8)
 * @return This buffer for chaining
 * @throws IllegalStateException if byteSize is not in 1..8
 */
fun WriteBuffer.setIndexNumberAndByteSize(
    index: Int,
    number: Long,
    byteSize: Int,
): WriteBuffer {
    check(byteSize in 1..Long.SIZE_BYTES) { "byte size out of range" }
    // Absolute sets, not a position round trip: a chain cannot seek back across links.
    for (i in 0 until byteSize) {
        val shift = if (byteOrder == ByteOrder.BIG_ENDIAN) byteSize - 1 - i else i
        set(index + i, (number shr (shift * Byte.SIZE_BITS)).toByte())
    }
    return this
}

@Suppress("NOTHING_TO_INLINE")
inline fun WriteBuffer.writeULong(uLong: ULong): WriteBuffer = writeLong(uLong.toLong())

@Suppress("NOTHING_TO_INLINE")
inline operator fun WriteBuffer.set(
    index: Int,
    uLong: ULong,
) = set(index, uLong.toLong())

/**
 * Writes all shorts from the array and advances position by `shorts.size * 2`.
 *
 * Uses the buffer's byte order for each short value.
 * Optimized implementations may process pairs of shorts as ints for better performance.
 *
 * @param shorts The short array to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeShorts(shorts: ShortArray): WriteBuffer = writeShorts(shorts, 0, shorts.size)

/**
 * Writes shorts from the array starting at [offset] for [length] elements.
 *
 * @param shorts The source short array
 * @param offset Starting index in the source array
 * @param length Number of shorts to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeShorts(
    shorts: ShortArray,
    offset: Int,
    length: Int,
): WriteBuffer {
    for (i in offset until offset + length) {
        writeShort(shorts[i])
    }
    return this
}

/**
 * Writes all ints from the array and advances position by `ints.size * 4`.
 *
 * Uses the buffer's byte order for each int value.
 * Optimized implementations may process pairs of ints as longs for ~3x better performance
 * when byte swapping is required.
 *
 * @param ints The int array to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeInts(ints: IntArray): WriteBuffer = writeInts(ints, 0, ints.size)

/**
 * Writes ints from the array starting at [offset] for [length] elements.
 *
 * @param ints The source int array
 * @param offset Starting index in the source array
 * @param length Number of ints to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeInts(
    ints: IntArray,
    offset: Int,
    length: Int,
): WriteBuffer {
    for (i in offset until offset + length) {
        writeInt(ints[i])
    }
    return this
}

/**
 * Writes all longs from the array and advances position by `longs.size * 8`.
 *
 * Uses the buffer's byte order for each long value.
 *
 * @param longs The long array to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeLongs(longs: LongArray): WriteBuffer = writeLongs(longs, 0, longs.size)

/**
 * Writes longs from the array starting at [offset] for [length] elements.
 *
 * @param longs The source long array
 * @param offset Starting index in the source array
 * @param length Number of longs to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeLongs(
    longs: LongArray,
    offset: Int,
    length: Int,
): WriteBuffer {
    for (i in offset until offset + length) {
        writeLong(longs[i])
    }
    return this
}

/**
 * Writes all floats from the array and advances position by `floats.size * 4`.
 *
 * @param floats The float array to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeFloats(floats: FloatArray): WriteBuffer = writeFloats(floats, 0, floats.size)

/**
 * Writes floats from the array starting at [offset] for [length] elements.
 *
 * @param floats The source float array
 * @param offset Starting index in the source array
 * @param length Number of floats to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeFloats(
    floats: FloatArray,
    offset: Int,
    length: Int,
): WriteBuffer {
    for (i in offset until offset + length) {
        writeFloat(floats[i])
    }
    return this
}

/**
 * Writes all doubles from the array and advances position by `doubles.size * 8`.
 *
 * @param doubles The double array to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeDoubles(doubles: DoubleArray): WriteBuffer = writeDoubles(doubles, 0, doubles.size)

/**
 * Writes doubles from the array starting at [offset] for [length] elements.
 *
 * @param doubles The source double array
 * @param offset Starting index in the source array
 * @param length Number of doubles to write
 * @return This buffer for chaining
 */
fun WriteBuffer.writeDoubles(
    doubles: DoubleArray,
    offset: Int,
    length: Int,
): WriteBuffer {
    for (i in offset until offset + length) {
        writeDouble(doubles[i])
    }
    return this
}

// ===== Fill =====

// A chain (buffer-pool) has no remaining space to fill: fill(Byte), a member, throws there, and so do these.
@OptIn(InternalBufferApi::class)
private fun WriteBuffer.checkFillable() {
    if (TextSinks.chain?.refusesFill(this) == true) {
        throw UnsupportedOperationException("a chain has no remaining space to fill")
    }
}

/**
 * Fills the remaining space in this buffer with the specified Short value.
 *
 * Uses optimized bulk writes (8 bytes at a time) when possible.
 * The remaining space must be a multiple of 2 bytes, otherwise an exception is thrown.
 *
 * @param value The Short value to fill with
 * @return This buffer for chaining
 * @throws IllegalArgumentException if remaining space is not a multiple of 2
 */
fun WriteBuffer.fill(value: Short): WriteBuffer {
    checkFillable()
    val count = remaining()
    require(count % Short.SIZE_BYTES == 0) { "Remaining space ($count) must be a multiple of 2 for Short fill" }
    if (count == 0) return this

    // Create a Long with the Short repeated 4 times for bulk writing
    val s = value.toLong() and BufferConstants.SHORT_MASK.toLong()
    val longValue = s * BufferConstants.SHORT_BROADCAST

    // Write 8 bytes (4 shorts) at a time
    var remaining = count
    while (remaining >= Long.SIZE_BYTES) {
        writeLong(longValue)
        remaining -= Long.SIZE_BYTES
    }

    // Write remaining shorts
    while (remaining >= Short.SIZE_BYTES) {
        writeShort(value)
        remaining -= Short.SIZE_BYTES
    }
    return this
}

/**
 * Fills the remaining space in this buffer with the specified Int value.
 *
 * Uses optimized bulk writes (8 bytes at a time) when possible.
 * The remaining space must be a multiple of 4 bytes, otherwise an exception is thrown.
 *
 * @param value The Int value to fill with
 * @return This buffer for chaining
 * @throws IllegalArgumentException if remaining space is not a multiple of 4
 */
fun WriteBuffer.fill(value: Int): WriteBuffer {
    checkFillable()
    val count = remaining()
    require(count % Int.SIZE_BYTES == 0) { "Remaining space ($count) must be a multiple of 4 for Int fill" }
    if (count == 0) return this

    // Create a Long with the Int repeated twice for bulk writing
    val i = value.toLong() and BufferConstants.INT_MASK
    val longValue = i * BufferConstants.INT_BROADCAST

    // Write 8 bytes (2 ints) at a time
    var remaining = count
    while (remaining >= Long.SIZE_BYTES) {
        writeLong(longValue)
        remaining -= Long.SIZE_BYTES
    }

    // Write remaining int if any
    if (remaining >= Int.SIZE_BYTES) {
        writeInt(value)
    }
    return this
}

/**
 * Fills the remaining space in this buffer with the specified Long value.
 *
 * Writes [value] repeatedly using the buffer's byte order. The remaining space
 * must be a multiple of 8 bytes, otherwise an exception is thrown.
 *
 * @param value The Long value to fill with
 * @return This buffer for chaining
 * @throws IllegalArgumentException if remaining space is not a multiple of 8
 */
fun WriteBuffer.fill(value: Long): WriteBuffer {
    checkFillable()
    val count = remaining()
    require(count % Long.SIZE_BYTES == 0) { "Remaining space ($count) must be a multiple of 8 for Long fill" }
    val iterations = count / Long.SIZE_BYTES
    for (i in 0 until iterations) {
        writeLong(value)
    }
    return this
}
