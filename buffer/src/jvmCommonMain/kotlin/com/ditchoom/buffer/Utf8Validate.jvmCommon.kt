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
        validateHeapByteBuffer(bb, offset, length, from)
    }
}

internal actual fun ReadBuffer.decodeCheckedUtf8Platform(
    start: Int,
    length: Int,
): String? {
    // HotSpot's array loop is the measured-fastest decode; a runtime that prefers its platform decoder for long text keeps the generic path.
    if (this !is BaseJvmBuffer || utf8DecodeStrategy !== Utf8DecodeStrategy.ArrayLoop) return null
    return utf8DecodeScratch.get().decodeTrusted(this, start, length)
}
