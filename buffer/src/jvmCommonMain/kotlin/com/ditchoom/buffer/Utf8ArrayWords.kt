@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.nio.ByteOrder as JavaByteOrder

/**
 * Word reads from a byte array for the heap validator. JDK 11+ reads eight bytes through a byte-array
 * view, which C2 compiles to plain loads; `ByteBuffer.getLong` goes through `ScopedMemoryAccess` and
 * measured about 15% slower on CJK text. JDK 8-10 and Android have no such view and keep the
 * `ByteBuffer` reads ([AVAILABLE] is false there).
 */
internal expect object Utf8ArrayWords {
    val AVAILABLE: Boolean

    /** The eight bytes at [index], first byte in the low bits (little-endian). Only when [AVAILABLE]. */
    fun word(
        array: ByteArray,
        index: Int,
    ): Long
}

/** Validates the absolute range `[offset, offset + length)` of a heap [bb]. */
internal fun validateHeapByteBuffer(
    bb: ByteBuffer,
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress {
    if (Utf8ArrayWords.AVAILABLE && bb.hasArray()) {
        val array = bb.array()
        val base = bb.arrayOffset()
        return utf8Validate(
            offset,
            length,
            from,
            word = { Utf8ArrayWords.word(array, base + it) },
            byteAt = { array[base + it].toInt() and 0xFF },
        )
    }
    val little = bb.order() == JavaByteOrder.LITTLE_ENDIAN
    return utf8Validate(
        offset,
        length,
        from,
        word = { bb.getLong(it).let { raw -> if (little) raw else java.lang.Long.reverseBytes(raw) } },
        byteAt = { bb.get(it).toInt() and 0xFF },
    )
}
