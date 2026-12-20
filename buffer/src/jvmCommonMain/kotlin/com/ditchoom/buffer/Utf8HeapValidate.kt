@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.nio.ByteOrder as JavaByteOrder

/**
 * The UTF-8 validation of a heap buffer's range. JDK 11+ reads eight bytes at a time through a
 * byte-array view, which C2 compiles to plain loads; `ByteBuffer.getLong` goes through
 * `ScopedMemoryAccess` and measured about 15% slower on CJK text. JDK 8-10 and Android keep the
 * `ByteBuffer` reads.
 */
internal expect object Utf8HeapValidate {
    fun validate(
        buffer: ByteBuffer,
        offset: Int,
        length: Int,
        from: Utf8Progress.Valid,
    ): Utf8Progress
}

/** The validation over `ByteBuffer`'s own accessors, for runtimes without the array view. */
internal fun validateHeapByteBuffer(
    bb: ByteBuffer,
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress {
    val little = bb.order() == JavaByteOrder.LITTLE_ENDIAN
    return utf8Validate(
        offset,
        length,
        from,
        word = { bb.getLong(it).let { raw -> if (little) raw else java.lang.Long.reverseBytes(raw) } },
        byteAt = { bb.get(it).toInt() and 0xFF },
    )
}
