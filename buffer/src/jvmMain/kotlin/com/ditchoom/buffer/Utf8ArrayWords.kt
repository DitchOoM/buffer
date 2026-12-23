package com.ditchoom.buffer

import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.nio.ByteOrder

/** Eight bytes per read through a byte-array view. */
internal actual object Utf8ArrayWords {
    private val LONGS: VarHandle = MethodHandles.byteArrayViewVarHandle(LongArray::class.java, ByteOrder.LITTLE_ENDIAN)

    actual val AVAILABLE: Boolean = true

    actual fun word(
        array: ByteArray,
        index: Int,
    ): Long = LONGS.get(array, index) as Long
}
