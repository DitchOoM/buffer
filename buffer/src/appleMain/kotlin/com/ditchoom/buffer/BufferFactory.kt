@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.ditchoom.buffer

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.convert
import kotlinx.cinterop.toCPointer
import platform.Foundation.NSData
import platform.Foundation.NSMutableData
import platform.Foundation.create
import platform.Foundation.length

// =============================================================================
// v2 BufferFactory implementations
// =============================================================================

internal actual val defaultBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        @OptIn(UnsafeNumber::class)
        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            val data =
                NSMutableData.create(length = size.toIntOrThrow().convert())
                    ?: error("Failed to allocate NSMutableData of $size")
            return MutableDataBuffer(data, byteOrder = byteOrder)
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = ByteArrayBuffer(array, byteOrder = byteOrder)
    }

// An object, not a file-level val: K/N initializes a file's globals together, so a val here would
// construct this factory (and link ByteArrayBuffer) for every caller of BufferFactory.Default.
internal actual val managedBufferFactory: BufferFactory get() = ManagedBufferFactory

private object ManagedBufferFactory : BufferFactory {
    override val allocatesNativeMemory: Boolean get() = false

    override fun allocate(
        size: ByteCount,
        byteOrder: ByteOrder,
    ): PlatformBuffer = ByteArrayBuffer(ByteArray(size.toIntOrThrow()), byteOrder = byteOrder)

    override fun wrap(
        array: ByteArray,
        byteOrder: ByteOrder,
    ): PlatformBuffer = ByteArrayBuffer(array, byteOrder = byteOrder)
}

internal actual val sharedBufferFactory: BufferFactory = defaultBufferFactory

// Apple buffers use ARC (MutableDataBuffer) — already deterministic
private val deterministicFactoryInstance: BufferFactory = defaultBufferFactory

internal actual fun deterministicBufferFactory(threadConfined: Boolean): BufferFactory = deterministicFactoryInstance

/**
 * Wraps an existing NSData in a read-only buffer (zero-copy).
 *
 * The buffer shares memory with the original NSData. This is efficient for
 * reading data from Apple APIs without copying.
 *
 * @param data The NSData to wrap
 * @param byteOrder The byte order for multi-byte operations
 * @return An [NSDataBuffer] providing read-only access to the data
 */
fun PlatformBuffer.Companion.wrapReadOnly(
    data: NSData,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): ReadBuffer = NSDataBuffer(data, byteOrder)

/**
 * Wraps an existing NSData in a mutable buffer by creating a copy.
 *
 * This creates a new NSMutableData with a copy of the data to provide write operations.
 * For zero-copy read-only access, use [wrapReadOnly] instead.
 *
 * @param data The NSData to wrap
 * @param byteOrder The byte order for multi-byte operations
 * @return A [MutableDataBuffer] wrapping a mutable copy of the data
 */
@OptIn(UnsafeNumber::class)
fun PlatformBuffer.Companion.wrap(
    data: NSData,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): MutableDataBuffer {
    val mutableData = NSMutableData.create(data)
    return MutableDataBuffer(mutableData, byteOrder)
}

/**
 * Wraps an existing NSMutableData in a buffer (zero-copy).
 *
 * The buffer shares memory with the original NSMutableData.
 * Modifications to the buffer will be visible in the original data and vice versa.
 *
 * @param data The NSMutableData to wrap
 * @param byteOrder The byte order for multi-byte operations
 * @return A [MutableDataBuffer] wrapping the data
 */
fun PlatformBuffer.Companion.wrap(
    data: NSMutableData,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): MutableDataBuffer = MutableDataBuffer(data, byteOrder)

actual fun PlatformBuffer.Companion.wrapNativeAddress(
    address: Long,
    size: Int,
    byteOrder: ByteOrder,
): PlatformBuffer {
    val ptr =
        address.toCPointer<ByteVar>()
            ?: throw IllegalArgumentException("Cannot wrap null address (0)")
    // Use the CPointer constructor directly — bypasses NSMutableData entirely.
    // The buffer does NOT own this memory.
    return MutableDataBuffer(ptr, size, byteOrder)
}

// Default buffers here own no native memory, so a shared empty one is safe; same class the caller links.
internal actual val emptyBufferFactory: BufferFactory get() = defaultBufferFactory
