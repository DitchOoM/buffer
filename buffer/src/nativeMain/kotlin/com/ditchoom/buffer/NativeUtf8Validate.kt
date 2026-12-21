@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class, InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.cinterop.buf_utf8_first_malformed
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toCPointer

/**
 * UTF-8 validation of native memory in one C pass. A sequence the range cuts off is the returned state, not an
 * error: the tail (at most 3 bytes) goes through the shared loop and the rest through C, so a chunked stream
 * keeps the native speed on every chunk.
 */
@Suppress("ReturnCount")
internal fun ReadBuffer.nativeValidateUtf8(
    address: Long,
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress {
    var start = offset
    var remaining = length
    if (from.pendingBytes != 0) {
        // The bytes that finish the carried sequence, through the shared loop.
        val missing = Utf8Machine.totalBytes(from.kind) - from.pendingBytes
        val take = if (remaining < missing) remaining else missing
        val head = validateUtf8Common(start, take, from)
        if (head is Utf8Progress.Malformed || remaining < missing) return head
        start += take
        remaining -= take
    }
    val tail = utf8IncompleteTail(start, remaining) { getUnchecked(it).toInt() and 0xFF }
    val body = remaining - tail
    if (body > 0) {
        val bad =
            buf_utf8_first_malformed(
                (address + start).toCPointer<ByteVar>()!!.reinterpret<UByteVar>(),
                body.convert(),
            ).toInt()
        if (bad >= 0) return Utf8Progress.Malformed(start - offset + bad)
    }
    if (tail == 0) return Utf8Progress.Valid.Start
    val rest = validateUtf8Common(start + body, tail, Utf8Progress.Valid.Start)
    return if (rest is Utf8Progress.Malformed) Utf8Progress.Malformed(start - offset + body + rest.at) else rest
}

internal actual fun ReadBuffer.validateUtf8Platform(
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress {
    val native = nativeMemoryAccess ?: return validateUtf8Common(offset, length, from)
    return nativeValidateUtf8(native.nativeAddress, offset, length, from)
}

internal actual fun ReadBuffer.decodeCheckedUtf8Platform(
    start: Int,
    length: Int,
): String? {
    val native = nativeMemoryAccess ?: return decodeCheckedUtf8Managed(start, length)
    return decodeUtf8Trusted((native.nativeAddress + start).toCPointer<ByteVar>()!!, length)
}
