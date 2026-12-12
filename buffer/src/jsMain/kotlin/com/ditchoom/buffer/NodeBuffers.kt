package com.ditchoom.buffer

import org.khronos.webgl.Int8Array
import org.khronos.webgl.Uint8Array

/**
 * Wraps a received Node.js `Buffer` (or anything `Buffer.from` accepts) as a [PlatformBuffer] the caller owns.
 *
 * Node slices small `Buffer`s (`Buffer.from`, `allocUnsafe`, `unshift`ed or pushed stream chunks) out of a shared
 * pool `ArrayBuffer`, so the bytes of a pooled `Buffer` share memory with unrelated ones. A buffer handed to a
 * reader must not alias that pool: the pooled view is copied once, exactly when the `Buffer` does not own its whole
 * `ArrayBuffer` (`byteOffset > 0` or `byteLength < buffer.byteLength`). A `Buffer` that owns its `ArrayBuffer`
 * (what a `net.Socket` read delivers) is wrapped zero-copy. The returned buffer is positioned for reading
 * (position 0, limit = the byte count).
 *
 * A zero-copy wrap hands over the `Buffer`'s memory: the caller must not keep using that `Buffer`.
 */
fun PlatformBuffer.Companion.wrapNodeBuffer(
    nodeBuffer: Any,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): PlatformBuffer = JsBuffer(nodeBufferToInt8Array(nodeBuffer), byteOrder)

private fun nodeBufferToInt8Array(obj: Any): Int8Array =
    js(
        """
        var buf = Buffer.isBuffer(obj) ? obj : Buffer.from(obj);
        if (buf.byteOffset > 0 || buf.byteLength < buf.buffer.byteLength) {
            var copy = new Uint8Array(buf.byteLength);
            copy.set(buf);
            return new Int8Array(copy.buffer, 0, buf.byteLength);
        }
        return new Int8Array(buf.buffer, 0, buf.byteLength);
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
    require(offset >= 0 && length >= 0 && offset + length <= limit()) {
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
