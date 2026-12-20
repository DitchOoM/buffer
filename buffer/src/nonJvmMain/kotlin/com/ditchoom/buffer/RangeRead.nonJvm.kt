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
