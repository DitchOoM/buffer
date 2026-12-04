package com.ditchoom.buffer

/**
 * Interface for writing primitive values and byte sequences to a buffer.
 *
 * WriteBuffer provides two types of write operations:
 * - **Relative writes** (`writeByte()`, `writeInt()`, etc.) - Write at the current [position] and advance it
 * - **Absolute writes** (`set(index, value)`) - Write at a specific index without changing position
 *
 * ## Position and Limit
 *
 * The buffer maintains a [position] cursor and a [limit] boundary:
 * - [position]: Current write location (0 to limit-1)
 * - [limit]: Maximum writable position (typically equals capacity)
 * - [remaining]: Bytes available to write (limit - position)
 *
 * ```
 * [0]...[position]...[limit/capacity]
 *       ^cursor      ^end of buffer
 * ```
 *
 * ## Byte Order
 *
 * Multi-byte writes respect the buffer's [byteOrder]:
 * - [ByteOrder.BIG_ENDIAN]: Most significant byte first (network byte order)
 * - [ByteOrder.LITTLE_ENDIAN]: Least significant byte first (x86/ARM native)
 *
 * ```kotlin
 * buffer.writeShort(0x1234.toShort())
 * // BIG_ENDIAN: writes [0x12, 0x34]
 * // LITTLE_ENDIAN: writes [0x34, 0x12]
 * ```
 *
 * ## Thread Safety
 *
 * WriteBuffer is NOT thread-safe. External synchronization is required for concurrent access.
 *
 * ## Example Usage
 *
 * ```kotlin
 * val buffer = BufferFactory.Default.allocate(100)
 * buffer.writeInt(42)
 * buffer.writeString("Hello")
 * buffer.resetForRead()  // Switch to read mode
 * ```
 *
 * @see ReadBuffer for read operations
 * @see BufferFactory for creating buffers
 */
interface WriteBuffer : PositionBuffer {
    /**
     * Prepares the buffer for writing by setting position to 0 and limit to capacity.
     *
     * Call this to reset a buffer for reuse:
     * ```kotlin
     * buffer.resetForWrite()  // position=0, limit=capacity
     * buffer.writeInt(42)
     * ```
     */
    fun resetForWrite()

    /**
     * Writes a single byte at the current position and advances position by 1.
     *
     * @param byte The byte value to write
     * @return This buffer for chaining
     */
    fun writeByte(byte: Byte): WriteBuffer

    /**
     * Sets a byte at the specified absolute index without changing position.
     *
     * @param index The absolute index to write to (0 to capacity-1)
     * @param byte The byte value to write
     * @return This buffer for chaining
     */
    operator fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer

    @Deprecated(
        "Use writeByte for explicitness. This will be removed in the next release",
        ReplaceWith("writeByte(byte)"),
    )
    fun write(byte: Byte): WriteBuffer = writeByte(byte)

    /**
     * Writes all bytes from the array and advances position by `bytes.size`.
     *
     * @param bytes The byte array to write
     * @return This buffer for chaining
     */
    fun writeBytes(bytes: ByteArray): WriteBuffer = writeBytes(bytes, 0, bytes.size)

    @Deprecated(
        "Use writeBytes for explicitness. This will be removed in the next release",
        ReplaceWith("writeBytes(bytes)"),
    )
    fun write(bytes: ByteArray): WriteBuffer = writeBytes(bytes)

    /**
     * Writes bytes from the array starting at [offset] for [length] bytes.
     *
     * @param bytes The source byte array
     * @param offset Starting position in the source array
     * @param length Number of bytes to write
     * @return This buffer for chaining
     */
    fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer

    @Deprecated(
        "Use writeBytes for explicitness. This will be removed in the next release",
        ReplaceWith("writeBytes(bytes, offset, length)"),
    )
    fun write(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer = writeBytes(bytes, offset, length)

    /** Writes an unsigned byte and advances position by 1. */
    fun writeUByte(uByte: UByte): WriteBuffer = writeByte(uByte.toByte())

    /** Sets an unsigned byte at the specified index without changing position. */
    operator fun set(
        index: Int,
        uByte: UByte,
    ) = set(index, uByte.toByte())

    @Deprecated(
        "Use writeUByte for explicitness. This will be removed in the next release",
        ReplaceWith("writeUByte(uByte)"),
    )
    fun write(uByte: UByte): WriteBuffer = writeUByte(uByte)

    /**
     * Writes a 16-bit signed integer at the current position and advances position by 2.
     *
     * Byte order is determined by [byteOrder]:
     * - BIG_ENDIAN: `0x1234` → bytes `[0x12, 0x34]`
     * - LITTLE_ENDIAN: `0x1234` → bytes `[0x34, 0x12]`
     */
    fun writeShort(short: Short): WriteBuffer {
        val value = short.toInt()
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            writeByte((value shr Byte.SIZE_BITS).toByte())
            writeByte(value.toByte())
        } else {
            writeByte(value.toByte())
            writeByte((value shr Byte.SIZE_BITS).toByte())
        }
        return this
    }

    /** Sets a 16-bit signed integer at the specified index without changing position. */
    operator fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        val value = short.toInt()
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            set(index, (value shr Byte.SIZE_BITS).toByte())
            set(index + 1, value.toByte())
        } else {
            set(index, value.toByte())
            set(index + 1, (value shr Byte.SIZE_BITS).toByte())
        }
        return this
    }

    @Deprecated(
        "Use writeShort for explicitness. This will be removed in the next release",
        ReplaceWith("writeShort(short)"),
    )
    fun write(short: Short): WriteBuffer = writeUShort(short.toUShort())

    /** Writes a 16-bit unsigned integer and advances position by 2. */
    fun writeUShort(uShort: UShort): WriteBuffer = writeShort(uShort.toShort())

    /** Sets a 16-bit unsigned integer at the specified index without changing position. */
    operator fun set(
        index: Int,
        uShort: UShort,
    ) = set(index, uShort.toShort())

    @Deprecated(
        "Use writeUShort for explicitness. This will be removed in the next release",
        ReplaceWith("writeUShort(uShort)"),
    )
    fun write(uShort: UShort): WriteBuffer = writeUShort(uShort)

    /**
     * Writes a 32-bit signed integer at the current position and advances position by 4.
     *
     * Byte order is determined by [byteOrder].
     */
    fun writeInt(int: Int): WriteBuffer {
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            writeShort((int shr Short.SIZE_BITS).toShort())
            writeShort(int.toShort())
        } else {
            writeShort(int.toShort())
            writeShort((int shr Short.SIZE_BITS).toShort())
        }
        return this
    }

    /** Sets a 32-bit signed integer at the specified index without changing position. */
    operator fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            set(index, (int shr Short.SIZE_BITS).toShort())
            set(index + Short.SIZE_BYTES, int.toShort())
        } else {
            set(index, int.toShort())
            set(index + Short.SIZE_BYTES, (int shr Short.SIZE_BITS).toShort())
        }
        return this
    }

    @Deprecated(
        "Use writeInt for explicitness. This will be removed in the next release",
        ReplaceWith("writeInt(int)"),
    )
    fun write(int: Int): WriteBuffer = writeInt(int)

    /** Writes a 32-bit unsigned integer and advances position by 4. */
    fun writeUInt(uInt: UInt): WriteBuffer = writeInt(uInt.toInt())

    /** Sets a 32-bit unsigned integer at the specified index without changing position. */
    operator fun set(
        index: Int,
        uInt: UInt,
    ) = set(index, uInt.toInt())

    @Deprecated(
        "Use writeUInt for explicitness. This will be removed in the next release",
        ReplaceWith("writeUInt(uInt)"),
    )
    fun write(uInt: UInt): WriteBuffer = writeUInt(uInt)

    /**
     * Writes a 64-bit signed integer at the current position and advances position by 8.
     *
     * Byte order is determined by [byteOrder].
     */
    fun writeLong(long: Long): WriteBuffer {
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            writeInt((long shr Int.SIZE_BITS).toInt())
            writeInt(long.toInt())
        } else {
            writeInt(long.toInt())
            writeInt((long shr Int.SIZE_BITS).toInt())
        }
        return this
    }

    /** Sets a 64-bit signed integer at the specified index without changing position. */
    operator fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            set(index, (long shr Int.SIZE_BITS).toInt())
            set(index + Int.SIZE_BYTES, long.toInt())
        } else {
            set(index, long.toInt())
            set(index + Int.SIZE_BYTES, (long shr Int.SIZE_BITS).toInt())
        }
        return this
    }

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
    fun writeNumberOfByteSize(
        number: Long,
        byteSize: Int,
    ): WriteBuffer {
        check(byteSize in 1..Long.SIZE_BYTES) { "byte size out of range" }
        val byteSizeRange =
            when (byteOrder) {
                ByteOrder.LITTLE_ENDIAN -> 0 until byteSize
                ByteOrder.BIG_ENDIAN -> byteSize - 1 downTo 0
            }
        for (i in byteSizeRange) {
            val bitIndex = i * Byte.SIZE_BITS
            writeByte((number shr bitIndex and BufferConstants.BYTE_MASK.toLong()).toByte())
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
    fun setIndexNumberAndByteSize(
        index: Int,
        number: Long,
        byteSize: Int,
    ): WriteBuffer {
        check(byteSize in 1..Long.SIZE_BYTES) { "byte size out of range" }
        val p = position()
        position(index)
        writeNumberOfByteSize(number, byteSize)
        position(p)
        return this
    }

    @Deprecated(
        "Use writeLong for explicitness. This will be removed in the next release",
        ReplaceWith("writeLong(long)"),
    )
    fun write(long: Long): WriteBuffer = writeLong(long)

    /** Writes a 64-bit unsigned integer and advances position by 8. */
    fun writeULong(uLong: ULong): WriteBuffer = writeLong(uLong.toLong())

    /** Sets a 64-bit unsigned integer at the specified index without changing position. */
    operator fun set(
        index: Int,
        uLong: ULong,
    ) = set(index, uLong.toLong())

    @Deprecated(
        "Use writeULong for explicitness. This will be removed in the next release",
        ReplaceWith("writeULong(uLong)"),
    )
    fun write(uLong: ULong): WriteBuffer = writeULong(uLong)

    /** Writes a 32-bit IEEE 754 floating point and advances position by 4. */
    fun writeFloat(float: Float): WriteBuffer = writeInt(float.toRawBits())

    /** Sets a 32-bit IEEE 754 floating point at the specified index. */
    operator fun set(
        index: Int,
        float: Float,
    ) = set(index, float.toRawBits())

    @Deprecated(
        "Use writeFloat for explicitness. This will be removed in the next release",
        ReplaceWith("writeFloat(float)"),
    )
    fun write(float: Float): WriteBuffer = writeFloat(float)

    /** Writes a 64-bit IEEE 754 double precision floating point and advances position by 8. */
    fun writeDouble(double: Double): WriteBuffer = writeLong(double.toRawBits())

    /** Sets a 64-bit IEEE 754 double precision floating point at the specified index. */
    operator fun set(
        index: Int,
        double: Double,
    ) = set(index, double.toRawBits())

    @Deprecated(
        "Use writeDouble for explicitness. This will be removed in the next release",
        ReplaceWith("writeDouble(double)"),
    )
    fun write(double: Double): WriteBuffer = writeDouble(double)

    @Deprecated(
        "Use writeString(txt, Charset.UTF8) instead",
        ReplaceWith("writeString(text, Charset.UTF8)", "com.ditchoom.buffer.Charset"),
    )
    fun writeUtf8(text: CharSequence): WriteBuffer = writeString(text, Charset.UTF8)

    /**
     * Writes a string and advances position by the encoded byte length.
     *
     * See [ReadBuffer.readString] for charset support by platform.
     *
     * @param text The string to write
     * @param charset Character encoding to use (default: UTF-8)
     * @return This buffer for chaining
     * @throws UnsupportedOperationException if the charset is not supported on this platform
     */
    fun writeString(
        text: CharSequence,
        charset: Charset = Charset.UTF8,
    ): WriteBuffer

    /**
     * Writes [text] under the given [policy] and advances position by the bytes written.
     *
     * The result type is chosen by the policy — see [TextPolicy]. Guarantees, on every platform:
     * - a fluent policy's `size(text)` reports exactly the bytes this call writes;
     * - identical bytes for identical `(text, policy)` inputs;
     * - rejection ([Utf8.Strict] throw, [Utf8.Checked] outcome) writes nothing (position unchanged);
     * - insufficient remaining capacity throws [BufferOverflowException] — unreachable when the
     *   buffer was sized from the same policy.
     *
     * This is the only text-encode member; platform implementations override it for fast paths.
     * The default routes through [writeBytes] using the common reference encoder, so it is correct
     * for any implementation, including wrappers. No `writeText(text)` member will ever be added;
     * the one-argument form is provided as an extension and stays an extension.
     */
    fun <W> writeText(
        text: CharSequence,
        policy: TextPolicy<W, *>,
    ): W =
        dispatchWriteText(text, policy) { t ->
            val bytes = Utf8TextEncoder.encodeSubstituting(t)
            writeBytes(bytes)
            bytes.size
        }

    /**
     * Writes all remaining bytes from the source buffer and advances both positions.
     *
     * After this operation:
     * - This buffer's position advances by `buffer.remaining()`
     * - The source buffer's position advances to its limit
     *
     * @param buffer The source buffer to read from
     */
    fun write(buffer: ReadBuffer)

    /**
     * Copies [length] bytes of [source], starting at its absolute index [sourceOffset], to this
     * buffer's position and advances this buffer's position by [length]. Never moves [source]: its
     * position and limit are unchanged, so the same view can be sized, written again or retried.
     *
     * Source and destination ranges must not overlap (e.g. [source] is a slice of this buffer); an
     * overlapping copy's result is unspecified.
     *
     * No intermediate copy on any platform: the bytes go straight from [source]'s array or address
     * to this buffer's (allocation-free on the JVM).
     *
     * @throws BufferUnderflowException if `[sourceOffset, sourceOffset + length)` is not inside
     *   `[0, source.limit())`; nothing is written.
     * @throws BufferOverflowException if [length] exceeds [remaining]; nothing is written.
     */
    fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) = writeRange(source, sourceOffset, length) { copyRangeByIndex(source, sourceOffset, length) }

    /**
     * Fills the remaining space in this buffer with the specified byte value.
     *
     * Uses optimized bulk writes (8 bytes at a time) when possible.
     * After this operation, position will equal limit.
     *
     * @param value The byte value to fill with
     * @return This buffer for chaining
     */
    fun fill(value: Byte): WriteBuffer {
        val count = remaining()
        if (count == 0) return this

        // Create a Long with the byte repeated 8 times for bulk writing
        val b = value.toLong() and BufferConstants.BYTE_MASK.toLong()
        val longValue = b * BufferConstants.BYTE_BROADCAST

        // Write 8 bytes at a time
        var remaining = count
        while (remaining >= Long.SIZE_BYTES) {
            writeLong(longValue)
            remaining -= Long.SIZE_BYTES
        }

        // Write remaining bytes
        while (remaining > 0) {
            writeByte(value)
            remaining--
        }
        return this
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
    fun fill(value: Short): WriteBuffer {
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
    fun fill(value: Int): WriteBuffer {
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
    fun fill(value: Long): WriteBuffer {
        val count = remaining()
        require(count % Long.SIZE_BYTES == 0) { "Remaining space ($count) must be a multiple of 8 for Long fill" }
        val iterations = count / Long.SIZE_BYTES
        for (i in 0 until iterations) {
            writeLong(value)
        }
        return this
    }

    // ===== Bulk Primitive Operations =====
    // These methods write arrays of primitives efficiently.
    // Optimized implementations may use SIMD-like patterns (long-pairs)
    // for ~3x performance improvement on byte-swapping operations.

    /**
     * Writes all shorts from the array and advances position by `shorts.size * 2`.
     *
     * Uses the buffer's byte order for each short value.
     * Optimized implementations may process pairs of shorts as ints for better performance.
     *
     * @param shorts The short array to write
     * @return This buffer for chaining
     */
    fun writeShorts(shorts: ShortArray): WriteBuffer = writeShorts(shorts, 0, shorts.size)

    /**
     * Writes shorts from the array starting at [offset] for [length] elements.
     *
     * @param shorts The source short array
     * @param offset Starting index in the source array
     * @param length Number of shorts to write
     * @return This buffer for chaining
     */
    fun writeShorts(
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
    fun writeInts(ints: IntArray): WriteBuffer = writeInts(ints, 0, ints.size)

    /**
     * Writes ints from the array starting at [offset] for [length] elements.
     *
     * @param ints The source int array
     * @param offset Starting index in the source array
     * @param length Number of ints to write
     * @return This buffer for chaining
     */
    fun writeInts(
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
    fun writeLongs(longs: LongArray): WriteBuffer = writeLongs(longs, 0, longs.size)

    /**
     * Writes longs from the array starting at [offset] for [length] elements.
     *
     * @param longs The source long array
     * @param offset Starting index in the source array
     * @param length Number of longs to write
     * @return This buffer for chaining
     */
    fun writeLongs(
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
    fun writeFloats(floats: FloatArray): WriteBuffer = writeFloats(floats, 0, floats.size)

    /**
     * Writes floats from the array starting at [offset] for [length] elements.
     *
     * @param floats The source float array
     * @param offset Starting index in the source array
     * @param length Number of floats to write
     * @return This buffer for chaining
     */
    fun writeFloats(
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
    fun writeDoubles(doubles: DoubleArray): WriteBuffer = writeDoubles(doubles, 0, doubles.size)

    /**
     * Writes doubles from the array starting at [offset] for [length] elements.
     *
     * @param doubles The source double array
     * @param offset Starting index in the source array
     * @param length Number of doubles to write
     * @return This buffer for chaining
     */
    fun writeDoubles(
        doubles: DoubleArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        for (i in offset until offset + length) {
            writeDouble(doubles[i])
        }
        return this
    }
}
