@file:Suppress("unused") // Loaded at runtime via multi-release JAR, not referenced directly

package com.ditchoom.buffer

import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.nio.ByteOrder

/** JDK 11+: eight bytes per read through a byte-array view, which C2 compiles to plain loads. */
internal object Utf8AsciiScan {
    private val LONGS: VarHandle = MethodHandles.byteArrayViewVarHandle(LongArray::class.java, ByteOrder.nativeOrder())

    @Suppress("MagicNumber")
    fun prefix(
        array: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        var i = 0
        while (i + 32 <= length) {
            val bits =
                (LONGS.get(array, offset + i) as Long) or (LONGS.get(array, offset + i + 8) as Long) or
                    (LONGS.get(array, offset + i + 16) as Long) or (LONGS.get(array, offset + i + 24) as Long)
            if (bits and -0x7f7f7f7f7f7f7f80L != 0L) break
            i += 32
        }
        while (i + 8 <= length) {
            if ((LONGS.get(array, offset + i) as Long) and -0x7f7f7f7f7f7f7f80L != 0L) break // 0x8080...80
            i += 8
        }
        while (i < length && array[offset + i] >= 0) i++
        return i
    }
}
