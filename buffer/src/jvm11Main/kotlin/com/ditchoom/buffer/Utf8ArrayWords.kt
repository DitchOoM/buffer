@file:Suppress("unused") // Loaded at runtime via multi-release JAR, not referenced directly

package com.ditchoom.buffer

import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.nio.ByteOrder

/** JDK 11+: eight bytes per read through a byte-array view. */
internal object Utf8ArrayWords {
    private val LONGS: VarHandle = MethodHandles.byteArrayViewVarHandle(LongArray::class.java, ByteOrder.LITTLE_ENDIAN)

    val AVAILABLE: Boolean = true

    fun word(
        array: ByteArray,
        index: Int,
    ): Long = LONGS.get(array, index) as Long
}
