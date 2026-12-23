package com.ditchoom.buffer

// CRC-32 content checksum over a byte region.
//
// This is the standard CRC-32 (ISO 3309 / ITU-T V.42 / zlib / PNG), reflected input and output,
// polynomial 0x04C11DB7 (reversed 0xEDB88320), init/xorout 0xFFFFFFFF — the check value of the
// ASCII string "123456789" is 0xCBF43926. It is distinct from [hashRange]'s FNV-1a-64 (a
// bucketing digest): CRC-32 is the wire checksum protocols specify, e.g. STUN FINGERPRINT
// (RFC 8489 §14.7, which is crc32 xor 0x5354554E).
//
// Implemented as a top-level extension in the same family as hash64()/regionEquals() rather than a
// ReadBuffer member: no protocol needs a native-accelerated CRC today (the covered spans — a STUN
// message, a PNG chunk — are small), so a common table walk keeps every buffer implementation
// sharing one path. Promote to a member with a cinterop override (cf. buf_fnv1a_64) if a hot bulk
// CRC path ever appears.
//
// The input is consumed in bulk 8-byte words (one getLongUnchecked per 8 bytes, byte-tail last),
// the same pattern as bufferHashCode()/contentEquals() — a single up-front bounds check then
// unchecked reads. Unlike FNV, a CRC is a byte-ordered wire value, so the word's first four bytes are
// read in ascending address order (which depends on byteOrder). A word is folded by "slice-by-8": eight
// tables, one per byte of the word, looked up independently and combined with xor, instead of eight
// table steps that each wait for the one before; only the tail of fewer than 8 bytes takes the
// one-table step. Same value as the one-table walk (the tests pin the check value and compare lengths).

/** CRC-32 polynomial in reversed (LSB-first) bit order — the reflected form the table walk uses. */
private const val CRC32_REVERSED_POLYNOMIAL = 0xEDB88320.toInt()

/** Bits folded per table entry when building [CRC32_TABLE], and the CRC shift per byte step. */
private const val CRC32_TABLE_BITS = 8

/** Number of entries in the lookup table (one per byte value). */
private const val CRC32_TABLE_ENTRIES = 1 shl CRC32_TABLE_BITS

/** Low-byte mask for indexing the table with `(crc xor inputByte) and BYTE_MASK`. */
private const val BYTE_MASK = 0xFF

/** Bit width of a byte — the per-lane shift when splitting a bulk word into its 8 bytes. */
private const val BYTE_BITS = 8

/** Number of tables of slice-by-8: table k folds a byte that has k more bytes after it in the word. */
private const val CRC32_SLICES = 8

/**
 * [CRC32_SLICES] lookup tables of 256 entries computed once at class-init from [CRC32_REVERSED_POLYNOMIAL], in one [IntArray]: entry
 * `n` of table `k` is `CRC32_TABLE[k * CRC32_TABLE_ENTRIES + n]`; table 0 is the classic one-byte table and table k is table k - 1
 * advanced by one more zero byte. An array of Ints and not a buffer: a lookup is a load of one word on every platform, where a managed
 * buffer composes the word from four byte loads (measured on a release build of Kotlin/Native: the table walk was 4 ns per byte).
 */
private val CRC32_TABLE: IntArray =
    IntArray(CRC32_SLICES * CRC32_TABLE_ENTRIES).also { table ->
        for (n in 0 until CRC32_TABLE_ENTRIES) {
            var c = n
            repeat(CRC32_TABLE_BITS) {
                c = if (c and 1 != 0) CRC32_REVERSED_POLYNOMIAL xor (c ushr 1) else c ushr 1
            }
            table[n] = c
        }
        for (k in 1 until CRC32_SLICES) {
            for (n in 0 until CRC32_TABLE_ENTRIES) {
                val before = table[(k - 1) * CRC32_TABLE_ENTRIES + n]
                table[k * CRC32_TABLE_ENTRIES + n] = table[before and BYTE_MASK] xor (before ushr CRC32_TABLE_BITS)
            }
        }
    }

/** Folds one input byte [b] into the running [crc]. */
private inline fun crc32Step(
    crc: Int,
    b: Int,
): Int = CRC32_TABLE[(crc xor b) and BYTE_MASK] xor (crc ushr CRC32_TABLE_BITS)

/** Entry [index] (0..255) of table [slice]. */
private inline fun crc32Slice(
    slice: Int,
    index: Int,
): Int = CRC32_TABLE[slice * CRC32_TABLE_ENTRIES + index]

/**
 * CRC-32 (ISO 3309 / zlib) over the absolute byte range `[offset, offset + length)`.
 *
 * Reads the region in bulk 8-byte words after one up-front bounds check, and does not change
 * [position]. The value is byte-order-independent (a per-byte checksum) even though the bulk read
 * is not — the word is decomposed into bytes in address order. See the file header for the exact
 * CRC-32 variant.
 *
 * @param offset absolute index of the first byte
 * @param length number of bytes to checksum
 */
fun ReadBuffer.crc32(
    offset: Int,
    length: Int,
): UInt {
    requireRange(offset, length)
    var crc = -1 // 0xFFFFFFFF
    var i = 0
    val words = wholeWords(length, Long.SIZE_BYTES)
    val bigEndian = byteOrder == ByteOrder.BIG_ENDIAN
    while (i < words) {
        val w = getLongUnchecked(offset + i)
        // The first four bytes of the word in address order as a little-endian Int, then the next four.
        val first = if (bigEndian) (w ushr Int.SIZE_BITS).toInt().reverseBytes() else w.toInt()
        val second = if (bigEndian) w.toInt().reverseBytes() else (w ushr Int.SIZE_BITS).toInt()
        val x = crc xor first
        crc = crc32Slice(7, x and BYTE_MASK) xor
            crc32Slice(6, (x ushr BYTE_BITS) and BYTE_MASK) xor
            crc32Slice(5, (x ushr (2 * BYTE_BITS)) and BYTE_MASK) xor
            crc32Slice(4, x ushr (3 * BYTE_BITS)) xor
            crc32Slice(3, second and BYTE_MASK) xor
            crc32Slice(2, (second ushr BYTE_BITS) and BYTE_MASK) xor
            crc32Slice(1, (second ushr (2 * BYTE_BITS)) and BYTE_MASK) xor
            crc32Slice(0, second ushr (3 * BYTE_BITS))
        i += Long.SIZE_BYTES
    }
    // per-byte: the tail of fewer than 8 bytes, through the one-table step
    while (i < length) {
        crc = crc32Step(crc, getUnchecked(offset + i).toInt())
        i++
    }
    return crc.inv().toUInt()
}

/**
 * CRC-32 over the remaining bytes (`position()` until `limit()`). Convenience for [crc32];
 * does not change [position].
 */
fun ReadBuffer.crc32(): UInt = crc32(position(), remaining())
