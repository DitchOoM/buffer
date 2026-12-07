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
