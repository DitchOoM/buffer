package com.ditchoom.buffer

internal actual fun ReadBuffer.getRangePlatform(
    index: Int,
    dst: ByteArray,
    offset: Int,
    length: Int,
): Boolean {
    val native = nativeMemoryAccess ?: return false
    UnsafeMemory.copyMemoryToArray(native.nativeAddress + index, dst, offset, length)
    return true
}

// No platform decoder of a range by index: the common body decodes in place from a backing array or after one bulk copy.
internal actual fun ReadBuffer.decodeUtf8RangePlatform(
    index: Int,
    length: Int,
): String? = null
