@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import java.nio.ByteOrder as JavaByteOrder

private val NATIVE_LITTLE: Boolean = JavaByteOrder.nativeOrder() == JavaByteOrder.LITTLE_ENDIAN

internal actual fun ReadBuffer.validateUtf8Platform(
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress {
    val jvm = this as? BaseJvmBuffer ?: (unwrapFully() as? BaseJvmBuffer) ?: return validateUtf8Common(offset, length, from)
    val bb = jvm.byteBuffer
    val base = jvm.uncheckedBase()
    return if (base != 0L) {
        // Direct memory: 8-byte loads at the address, no per-access session check.
        utf8Validate(
            offset,
            length,
            from,
            word = { uncheckedGetLong(base + it).let { raw -> if (NATIVE_LITTLE) raw else java.lang.Long.reverseBytes(raw) } },
            byteAt = { bb.get(it).toInt() and 0xFF },
        )
    } else {
        val little = bb.order() == JavaByteOrder.LITTLE_ENDIAN
        utf8Validate(
            offset,
            length,
            from,
            word = { bb.getLong(it).let { raw -> if (little) raw else java.lang.Long.reverseBytes(raw) } },
            byteAt = { bb.get(it).toInt() and 0xFF },
        )
    }
}
