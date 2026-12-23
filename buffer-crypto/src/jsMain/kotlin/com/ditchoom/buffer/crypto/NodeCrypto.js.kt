@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.JsBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.asUint8Array
import com.ditchoom.buffer.rangeFits
import com.ditchoom.buffer.unwrapFully
import org.khronos.webgl.Uint8Array

/*
 * js actual of the node:crypto bridge. Buffers are `Int8Array`s over the buffer's own memory, so
 * [ReadBuffer.nodeBytes] is a view (no copy) for a JsBuffer, and results are copied once, in bulk, into the
 * destination (`TypedArray.set`).
 */

internal actual fun nodeCryptoAvailable(): Boolean =
    js(
        """
        typeof process !== 'undefined' && process.versions != null && process.versions.node != null &&
        (typeof process.getBuiltinModule === 'function' ||
         (process.mainModule != null && typeof process.mainModule.require === 'function'))
        """,
    ) as Boolean

internal actual class NodeBytes(
    val array: Uint8Array,
    private val owned: Boolean,
) {
    actual val size: Int get() = array.length

    actual fun release() {
        if (owned) fillZero(array)
    }
}

@Suppress("UnusedParameter") // referenced inside the js(...) template
private fun fillZero(array: Uint8Array) {
    js("array.fill(0)")
}

internal actual fun ReadBuffer.nodeBytes(): NodeBytes {
    // asUint8Array views a JsBuffer in place and copies any other buffer once; only the copy is ours to wipe.
    val view = asUint8Array()
    return NodeBytes(view, owned = unwrapFully() !is JsBuffer)
}

private val bridge: dynamic = js(NODE_CRYPTO_BRIDGE)

internal actual fun nodeCrypto(
    op: Int,
    id: Int,
    a: NodeBytes?,
    b: NodeBytes?,
    c: NodeBytes?,
    d: NodeBytes?,
): NodeBytes? {
    val result: Uint8Array? = bridge(op, id, a?.array, b?.array, c?.array, d?.array).unsafeCast<Uint8Array?>()
    return result?.let { NodeBytes(it, owned = true) }
}

@Suppress("UnusedParameter") // referenced inside the js(...) template
private fun copyInto(
    target: org.khronos.webgl.Int8Array,
    targetOffset: Int,
    source: Uint8Array,
    sourceOffset: Int,
    length: Int,
) {
    js(
        """
        new Uint8Array(target.buffer, target.byteOffset + targetOffset, length)
            .set(new Uint8Array(source.buffer, source.byteOffset + sourceOffset, length))
        """,
    )
}

@Suppress("UnusedParameter") // referenced inside the js(...) template
private fun byteAt(
    source: Uint8Array,
    index: Int,
): Int = js("source[index]") as Int

internal actual fun NodeBytes.writeTo(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    require(rangeFits(offset, length, size)) { "$length bytes at $offset are outside $size bytes" }
    require(dest.remaining() >= length) { "dest needs $length bytes remaining, has ${dest.remaining()}" }
    val target = (dest as? ReadBuffer)?.unwrapFully()
    if (target is JsBuffer) {
        val position = dest.position()
        copyInto(target.buffer, position, array, offset, length)
        dest.position(position + length)
    } else {
        for (i in 0 until length) dest.writeByte(byteAt(array, offset + i).toByte())
    }
}
