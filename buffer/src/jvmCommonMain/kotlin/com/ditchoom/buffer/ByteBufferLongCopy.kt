package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Above this many bytes one bulk relative put through a duplicate of the source beats the word loop (measured on JDK 17: a tie at
 * 32 B, 2x at 64 B, 15x at 1 KiB, 12x at 64 KiB); at or below it the loop wins because the duplicate costs a fixed few ns.
 */
private const val BULK_PUT_THRESHOLD = 32

/**
 * The body of [copyByteBufferRange] for runtimes without the bulk absolute put (JDK 8-20, Android): short ranges move eight
 * bytes at a time; longer ones use one bulk put from a duplicate of [src] limited to the range, which needs neither
 * `--add-opens` nor Unsafe and costs one small object (the duplicate) instead of a word loop. Neither buffer's position or
 * limit changes: [dst]'s position is restored.
 */
internal fun copyByteBufferRangeByLongs(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteBuffer,
    dstIndex: Int,
    length: Int,
) {
    if (length > BULK_PUT_THRESHOLD) {
        val range = src.duplicate()
        range.limit(srcIndex + length).position(srcIndex)
        val dstPosition = dst.position()
        dst.position(dstIndex)
        dst.put(range)
        dst.position(dstPosition)
        return
    }
    // getLong/putLong each apply their own buffer's order; a mismatch would swap every word.
    val swap = src.order() != dst.order()
    var copied = 0
    while (length - copied >= Long.SIZE_BYTES) {
        val word = src.getLong(srcIndex + copied)
        dst.putLong(dstIndex + copied, if (swap) java.lang.Long.reverseBytes(word) else word)
        copied += Long.SIZE_BYTES
    }
    while (copied < length) {
        dst.put(dstIndex + copied, src.get(srcIndex + copied))
        copied++
    }
}

/**
 * Above this many bytes one bulk get through a duplicate beats the byte loop (measured on JDK 17: a tie at 16 B, 0.5x the time
 * at 64 B, 0.11x at 1 KiB, 0.17x at 64 KiB); at or below it the loop wins because the duplicate costs a fixed few ns.
 */
private const val BULK_GET_THRESHOLD = 16

/**
 * The body of [copyByteBufferRangeToArray] for runtimes without the bulk absolute get (JDK 8-12, Android below API 34 and the
 * JDK 17-20 plain tier): short ranges move a byte at a time; longer ones use one bulk get from a duplicate of [src] limited to
 * the range, so [src]'s own position and limit are never touched (views over one base can read at once).
 */
@Suppress("NoByteArrayInProd") // the caller's destination array: a platform boundary (JDK decoders, array reads)
internal fun copyByteBufferRangeToArrayBulk(
    src: ByteBuffer,
    srcIndex: Int,
    dst: ByteArray,
    dstIndex: Int,
    length: Int,
) {
    if (length > BULK_GET_THRESHOLD) {
        val range = src.duplicate()
        range.limit(srcIndex + length).position(srcIndex)
        range.get(dst, dstIndex, length)
        return
    }
    for (i in 0 until length) dst[dstIndex + i] = src.get(srcIndex + i)
}
