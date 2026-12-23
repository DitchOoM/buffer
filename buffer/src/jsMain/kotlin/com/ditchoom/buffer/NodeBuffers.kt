@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import org.khronos.webgl.Int8Array
import org.khronos.webgl.Uint8Array

/**
 * Wraps a received Node.js `Buffer` (or anything `Buffer.from` accepts) as a [PlatformBuffer], zero-copy, always.
 *
 * The result aliases exactly the bytes `[byteOffset, byteOffset + byteLength)` of the `Buffer`'s `ArrayBuffer`
 * (`new Int8Array(buf.buffer, buf.byteOffset, buf.byteLength)`): capacity equals the `Buffer`'s length, never the
 * whole `ArrayBuffer`. It is positioned for reading (position 0, limit = the byte count).
 *
 * Ownership is handed over: the chunk belongs to the reader from here on, and the producer must not mutate it
 * (Node's stream contract forbids touching a chunk after pushing it, and Node never reuses pool memory after
 * handing it out). A small view into a pool slab (`Buffer.from`, `allocUnsafe`) keeps that whole slab reachable
 * until the wrapper is released.
 */
fun PlatformBuffer.Companion.wrapNodeBuffer(
    nodeBuffer: Any,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): PlatformBuffer = JsBuffer(nodeBufferToInt8Array(nodeBuffer), byteOrder)

private fun nodeBufferToInt8Array(obj: Any): Int8Array =
    js(
        """
        var buf = Buffer.isBuffer(obj) ? obj : Buffer.from(obj);
        return new Int8Array(buf.buffer, buf.byteOffset, buf.byteLength);
        """,
    ) as Int8Array

/**
 * A [Uint8Array] over this buffer's remaining bytes, for handing to a JS API (`socket.write`, `dgram.send`,
 * `WebTransport` streams). Does not consume: the position and limit are untouched.
 *
 * Zero-copy for a [JsBuffer] (a view of its backing `ArrayBuffer`, so the caller must not write the buffer while the
 * view is in use); any other [ReadBuffer] is copied once, in bulk.
 */
fun ReadBuffer.asUint8Array(): Uint8Array = asUint8Array(position(), remaining())

/**
 * A [Uint8Array] over [length] bytes starting at absolute index [offset], leaving this buffer's position and limit
 * unchanged. Same copy rule as [asUint8Array].
 */
fun ReadBuffer.asUint8Array(
    offset: Int,
    length: Int,
): Uint8Array {
    require(rangeFits(offset, length, limit())) {
        "offset=$offset length=$length outside limit=${limit()}"
    }
    val unwrapped = unwrapFully()
    if (unwrapped is JsBuffer) {
        val array = unwrapped.buffer
        return Uint8Array(array.buffer, array.byteOffset + offset, length)
    }
    val copy = Uint8Array(length)
    val into = copy.unsafeCast<ByteArray>() // ByteArray IS Int8Array on Kotlin/JS: the cast is free
    val ahead = offset - position()
    if (ahead >= 0) {
        // A slice has its own cursor, so this buffer's position is never touched; readInto (unlike
        // readByteArray, which may alias) copies, in bulk where the buffer can.
        val window = slice()
        window.position(ahead)
        window.readInto(into, 0, length)
    } else {
        for (i in 0 until length) into[i] = get(offset + i) // behind the cursor: only absolute reads reach it
    }
    return copy
}
