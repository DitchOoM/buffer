package com.ditchoom.buffer

internal actual fun ReadBuffer.getRangePlatform(
    index: Int,
    dst: ByteArray,
    offset: Int,
    length: Int,
): Boolean {
    val actual = (this as? BaseJvmBuffer) ?: (unwrapFully() as? BaseJvmBuffer) ?: return false
    val source = actual.byteBuffer
    if (source.hasArray()) {
        System.arraycopy(source.array(), source.arrayOffset() + index, dst, offset, length)
    } else {
        copyByteBufferRangeToArray(source, index, dst, offset, length)
    }
    return true
}

internal actual fun ReadBuffer.decodeUtf8RangePlatform(
    index: Int,
    length: Int,
): String? = ((this as? BaseJvmBuffer) ?: (unwrapFully() as? BaseJvmBuffer))?.decodeUtf8Range(index, length)
