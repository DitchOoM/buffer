package com.ditchoom.buffer

internal actual fun ReadBuffer.hashRangePlatform(
    offset: Int,
    length: Int,
): Long = hashRangeCommon(offset, length)

internal actual fun ReadBuffer.encodeHexIntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    upperCase: Boolean,
) = encodeHexIntoCommon(dest, offset, length, upperCase)

internal actual fun ReadBuffer.decodeHexIntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    val jvm = jvmBuffer() ?: return decodeHexIntoCommon(dest, offset, length)
    jvm.decodeHexIntoJvm(dest, offset, length)
}

internal actual fun ReadBuffer.encodeBase64IntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    urlSafe: Boolean,
    padded: Boolean,
) = encodeBase64IntoCommon(dest, offset, length, urlSafe, padded)

internal actual fun ReadBuffer.decodeBase64IntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) = decodeBase64IntoCommon(dest, offset, length)

// The JVM bodies live on BaseJvmBuffer as final (non-virtual) members; one class check picks them.
private fun ReadBuffer.jvmBuffer(): BaseJvmBuffer? = this as? BaseJvmBuffer ?: (unwrapFully() as? BaseJvmBuffer)

internal actual fun ReadBuffer.indexOfShortPlatform(
    value: Short,
    aligned: Boolean,
): Int = jvmBuffer()?.indexOfShortJvm(value, aligned) ?: indexOfShortCommon(value, aligned)

internal actual fun ReadBuffer.indexOfIntPlatform(
    value: Int,
    aligned: Boolean,
): Int = jvmBuffer()?.indexOfIntJvm(value, aligned) ?: indexOfIntCommon(value, aligned)

internal actual fun ReadBuffer.indexOfLongPlatform(
    value: Long,
    aligned: Boolean,
): Int = jvmBuffer()?.indexOfLongJvm(value, aligned) ?: indexOfLongCommon(value, aligned)
