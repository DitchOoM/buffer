@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.cinterop.buf_indexof_int
import com.ditchoom.buffer.cinterop.buf_indexof_int_aligned
import com.ditchoom.buffer.cinterop.buf_indexof_long
import com.ditchoom.buffer.cinterop.buf_indexof_long_aligned
import com.ditchoom.buffer.cinterop.buf_indexof_short
import com.ditchoom.buffer.cinterop.buf_indexof_short_aligned
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import kotlinx.cinterop.toCPointer

// Native memory runs the C bodies over raw pointers; anything else takes the common body.

internal actual fun ReadBuffer.hashRangePlatform(
    offset: Int,
    length: Int,
): Long {
    if (length == 0) return unwrapFully().hashRangeCommon(offset, length)
    return withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { hashRangeCommon(offset, length) }) { address ->
        nativeFnv1aHashRange(
            (address + offset).toCPointer<ByteVar>()!!,
            length,
            bigEndian = byteOrder == ByteOrder.BIG_ENDIAN,
        )
    }
}

internal actual fun ReadBuffer.encodeHexIntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    upperCase: Boolean,
) {
    val native = nativeMemoryAccess ?: return encodeHexIntoCommon(dest, offset, length, upperCase)
    nativeEncodeHexInto(native.nativeAddress, dest, offset, length, upperCase)
}

internal actual fun ReadBuffer.decodeHexIntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    val native = nativeMemoryAccess ?: return decodeHexIntoCommon(dest, offset, length)
    nativeDecodeHexInto(native.nativeAddress, dest, offset, length)
}

internal actual fun ReadBuffer.encodeBase64IntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    urlSafe: Boolean,
    padded: Boolean,
) {
    val native = nativeMemoryAccess ?: return encodeBase64IntoCommon(dest, offset, length, urlSafe, padded)
    nativeEncodeBase64Into(native.nativeAddress, dest, offset, length, urlSafe, padded)
}

internal actual fun ReadBuffer.decodeBase64IntoPlatform(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    val native = nativeMemoryAccess ?: return decodeBase64IntoCommon(dest, offset, length)
    nativeDecodeBase64Into(native.nativeAddress, dest, offset, length)
}

// The C scans compare host-order words; the host is little-endian on every K/N target.
private fun ReadBuffer.scanStart(address: Long) = (address + position()).toCPointer<UByteVar>()!!

internal actual fun ReadBuffer.indexOfShortPlatform(
    value: Short,
    aligned: Boolean,
): Int {
    val size = remaining()
    if (size < Short.SIZE_BYTES) return tooShort()
    val v = (if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value).toUShort()
    return withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { indexOfShortCommon(value, aligned) }) { address ->
        val p = scanStart(address)
        (if (aligned) buf_indexof_short_aligned(p, size.convert(), v) else buf_indexof_short(p, size.convert(), v)).toInt()
    }
}

internal actual fun ReadBuffer.indexOfIntPlatform(
    value: Int,
    aligned: Boolean,
): Int {
    val size = remaining()
    if (size < Int.SIZE_BYTES) return tooShort()
    val v = (if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value).toUInt()
    return withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { indexOfIntCommon(value, aligned) }) { address ->
        val p = scanStart(address)
        (if (aligned) buf_indexof_int_aligned(p, size.convert(), v) else buf_indexof_int(p, size.convert(), v)).toInt()
    }
}

internal actual fun ReadBuffer.indexOfLongPlatform(
    value: Long,
    aligned: Boolean,
): Int {
    val size = remaining()
    if (size < Long.SIZE_BYTES) return tooShort()
    val v = (if (byteOrder == ByteOrder.BIG_ENDIAN) value.reverseBytes() else value).toULong()
    return withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { indexOfLongCommon(value, aligned) }) { address ->
        val p = scanStart(address)
        (if (aligned) buf_indexof_long_aligned(p, size.convert(), v) else buf_indexof_long(p, size.convert(), v)).toInt()
    }
}
