@file:OptIn(ExperimentalWasmJsInterop::class, UnsafeWasmMemoryApi::class, InternalBufferApi::class)

package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.LinearBuffer
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.nativeMemoryAccess
import com.ditchoom.buffer.rangeFits
import com.ditchoom.buffer.unwrapFully
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.wasm.unsafe.UnsafeWasmMemoryApi
import kotlin.wasm.unsafe.WebAssembly
import kotlin.wasm.unsafe.wasmMemory

/*
 * wasmJs actual of the node:crypto bridge.
 *
 * Kotlin/Wasm memory is a WebAssembly linear memory that JS can see, so an input in a LinearBuffer
 * is handed to node as a `Uint8Array` VIEW over that memory (no copy). A buffer that is not in linear
 * memory (a managed `ByteArrayBuffer`) is staged once into a Default-factory LinearBuffer, bulk, and
 * wiped on release. Node returns a JS-heap array, so every result costs exactly one bulk copy back
 * into linear memory (`Uint8Array.set`, memcpy speed, no hex and no per-byte calls). The view is only
 * valid until the memory grows: the bridge runs synchronously and allocates nothing in Kotlin
 * between creating the views and the call returning.
 */

@JsFun(
    "() => typeof process !== 'undefined' && process.versions != null && process.versions.node != null && (typeof process.getBuiltinModule === 'function' || (process.mainModule != null && typeof process.mainModule.require === 'function'))",
)
private external fun jsNodeCryptoAvailable(): Boolean

internal actual fun nodeCryptoAvailable(): Boolean = jsNodeCryptoAvailable()

@JsFun("(memory, offset, length) => new Uint8Array(memory.buffer, offset, length)")
private external fun jsView(
    memory: WebAssembly.Memory,
    offset: Int,
    length: Int,
): JsAny

@JsFun("(a) => a.length")
private external fun jsLength(a: JsAny): Int

@JsFun("(a) => { a.fill(0); }")
private external fun jsFillZero(a: JsAny)

@JsFun(NODE_CRYPTO_BRIDGE)
private external fun jsBridge(
    op: Int,
    id: Int,
    a: JsAny?,
    b: JsAny?,
    c: JsAny?,
    d: JsAny?,
): JsAny?

internal actual class NodeBytes private constructor(
    private val address: Int,
    private val length: Int,
    private val result: JsAny?,
    /** True for node results and staging copies: bytes only we hold, wiped by [release]. */
    private val owned: Boolean,
    private val staging: PlatformBuffer?,
) {
    actual val size: Int get() = if (result != null) jsLength(result) else length

    /**
     * The JS array for this call. A linear-memory view is created HERE, at the moment of the bridge call, never
     * earlier: staging another input in between could grow the memory and detach a view made too soon.
     */
    val ref: JsAny get() = result ?: jsView(wasmMemory, address, length)

    actual fun release() {
        if (owned) jsFillZero(ref)
        staging?.freeNativeMemory()
    }

    companion object {
        fun inMemory(
            address: Int,
            length: Int,
            owned: Boolean,
            staging: PlatformBuffer?,
        ) = NodeBytes(address, length, null, owned, staging)

        fun result(array: JsAny) = NodeBytes(0, 0, array, owned = true, staging = null)
    }
}

internal actual fun ReadBuffer.nodeBytes(): NodeBytes {
    val source = unwrapFully()
    val length = source.remaining()
    val native = source.nativeMemoryAccess
    if (native != null) {
        return NodeBytes.inMemory(native.nativeAddress.toInt() + source.position(), length, owned = false, staging = null)
    }
    // Not in linear memory: one bulk copy into a staging block, wiped on release.
    val staging = BufferFactory.Default.allocate(maxOf(length, 1).bytes)
    staging.write(source.slice())
    val address =
        checkNotNull(staging.nativeMemoryAccess) { "BufferFactory.Default must yield native memory on wasmJs" }
            .nativeAddress
            .toInt()
    return NodeBytes.inMemory(address, length, owned = true, staging = staging)
}

internal actual fun nodeCrypto(
    op: Int,
    id: Int,
    a: NodeBytes?,
    b: NodeBytes?,
    c: NodeBytes?,
    d: NodeBytes?,
): NodeBytes? = jsBridge(op, id, a?.ref, b?.ref, c?.ref, d?.ref)?.let { NodeBytes.result(it) }

internal actual fun NodeBytes.writeTo(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
) {
    require(rangeFits(offset, length, size)) { "$length bytes at $offset are outside $size bytes" }
    require(dest.remaining() >= length) { "dest needs $length bytes remaining, has ${dest.remaining()}" }
    if (length == 0) return
    val target = (dest as? ReadBuffer)?.unwrapFully()
    if (target is LinearBuffer) {
        target.writeFromJsArray(ref, offset, length)
        return
    }
    // Destination outside linear memory: bulk copy through a staging block, then a buffer-to-buffer write.
    val staging = BufferFactory.Default.allocate(length.bytes)
    try {
        val linear = staging.unwrapFully() as LinearBuffer
        linear.writeFromJsArray(ref, offset, length)
        linear.resetForRead()
        dest.write(linear)
    } finally {
        staging.freeNativeMemory()
    }
}
