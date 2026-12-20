@file:Suppress("unused") // Loaded at runtime via multi-release JAR, not referenced directly
@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** JDK 11+: eight bytes per read through a byte-array view of the buffer's backing array. */
internal object Utf8HeapValidate {
    private val LONGS: VarHandle = MethodHandles.byteArrayViewVarHandle(LongArray::class.java, ByteOrder.LITTLE_ENDIAN)

    fun validate(
        buffer: ByteBuffer,
        offset: Int,
        length: Int,
        from: Utf8Progress.Valid,
    ): Utf8Progress {
        if (!buffer.hasArray()) return validateHeapByteBuffer(buffer, offset, length, from)
        val array = buffer.array()
        val base = buffer.arrayOffset()
        return utf8Validate(
            offset,
            length,
            from,
            word = { LONGS.get(array, base + it) as Long },
            byteAt = { array[base + it].toInt() and 0xFF },
        )
    }
}
