package com.ditchoom.buffer

import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array

// =============================================================================
// v2 BufferFactory implementations
// =============================================================================

internal actual val defaultBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = JsBuffer(Int8Array(size.toIntOrThrow()), byteOrder)

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer =
            JsBuffer(
                array.unsafeCast<Int8Array>(),
                byteOrder,
            )
    }

internal actual val managedBufferFactory: BufferFactory = defaultBufferFactory

// JS has no deterministic cleanup — GC-managed only
private val deterministicFactoryInstance: BufferFactory = defaultBufferFactory

internal actual fun deterministicBufferFactory(threadConfined: Boolean): BufferFactory = deterministicFactoryInstance

internal actual val sharedBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            // SharedArrayBuffer.slice(0, 0) hits a V8 species-constructor edge case
            // ("TypeError: SharedArrayBuffer subclass returned this from species
            // constructor") because the engine returns `this` for zero-length slices,
            // violating the spec requirement that the species constructor return a
            // fresh instance. Empty shared buffers carry no semantic value anyway —
            // fall through to the non-shared empty-buffer path.
            if (size == ByteCount.ZERO) {
                return JsBuffer(Int8Array(0), byteOrder)
            }
            val sizeBytes = size.toIntOrThrow()
            val sharedArrayBuffer =
                try {
                    SharedArrayBuffer(sizeBytes)
                } catch (_: Throwable) {
                    // A page that is not cross-origin isolated has no such class: a ReferenceError, which is no Kotlin Exception.
                    null
                }
            return if (sharedArrayBuffer != null) {
                val arrayBuffer = sharedArrayBuffer.unsafeCast<ArrayBuffer>().slice(0, sizeBytes)
                JsBuffer(Int8Array(arrayBuffer), byteOrder, sharedArrayBuffer = sharedArrayBuffer)
            } else {
                JsBuffer(Int8Array(sizeBytes), byteOrder)
            }
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer =
            JsBuffer(
                array.unsafeCast<Int8Array>(),
                byteOrder,
            )
    }

actual fun PlatformBuffer.Companion.wrapNativeAddress(
    address: Long,
    size: Int,
    byteOrder: ByteOrder,
): PlatformBuffer =
    throw UnsupportedOperationException(
        "wrapNativeAddress(Long) is not supported on JavaScript — JS has no global memory address space. " +
            "Use PlatformBuffer.wrap(Int8Array) or PlatformBuffer.wrap(ArrayBuffer) instead.",
    )

/**
 * Wraps an existing [Int8Array] as a [PlatformBuffer] (zero-copy).
 *
 * The buffer shares memory with the original typed array — modifications
 * to one are visible in the other. The buffer does not own the memory.
 *
 * This is the JS equivalent of [wrapNativeAddress] on other platforms.
 */
fun PlatformBuffer.Companion.wrap(
    int8Array: Int8Array,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): PlatformBuffer = JsBuffer(int8Array, byteOrder)

/**
 * Wraps an existing [ArrayBuffer] as a [PlatformBuffer] (zero-copy).
 *
 * Creates an [Int8Array] view over the entire ArrayBuffer. The buffer shares
 * memory with the original ArrayBuffer — modifications are visible in both.
 *
 * This is the JS equivalent of [wrapNativeAddress] on other platforms.
 */
fun PlatformBuffer.Companion.wrap(
    arrayBuffer: ArrayBuffer,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): PlatformBuffer = JsBuffer(Int8Array(arrayBuffer), byteOrder)

// Default buffers here own no native memory, so a shared empty one is safe; same class the caller links.
internal actual val emptyBufferFactory: BufferFactory get() = defaultBufferFactory
