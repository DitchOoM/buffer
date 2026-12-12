package com.ditchoom.buffer

// =============================================================================
// v2 BufferFactory implementations
// =============================================================================

/**
 * Allocates an owning [LinearBuffer] out of WASM linear memory.
 *
 * Linear memory is not garbage collected, so every buffer this returns must be released with
 * `freeNativeMemory()` / `use { }`; see [LinearBuffer] for the ownership rules.
 */
private fun allocateOwnedLinearBuffer(
    size: ByteCount,
    byteOrder: ByteOrder,
): PlatformBuffer {
    val sizeBytes = size.toIntOrThrow()
    val (offset, _) = LinearMemoryAllocator.allocate(sizeBytes)
    return LinearBuffer(offset, sizeBytes, byteOrder, owned = true)
}

internal actual val defaultBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = allocateOwnedLinearBuffer(size, byteOrder)

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = ByteArrayBuffer(array, byteOrder)
    }

internal actual val managedBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = false

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = ByteArrayBuffer(ByteArray(size.toIntOrThrow()), byteOrder)

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = ByteArrayBuffer(array, byteOrder)
    }

/**
 * WASM has no cross-process shared memory, so this falls back to Direct linear memory — same as the
 * JVM, Apple and Linux fallbacks. Bytes are visible to JavaScript in the same process (zero-copy via
 * `wasmMemory.buffer`), but not to another worker or process.
 */
internal actual val sharedBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = allocateOwnedLinearBuffer(size, byteOrder)

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = ByteArrayBuffer(array, byteOrder)
    }

/**
 * Deterministic cleanup on WASM is [LinearBuffer] itself: it implements [CloseableBuffer], and
 * `freeNativeMemory()` returns the block to [LinearMemoryAllocator] for reuse.
 *
 * This is the same buffer type the default factory hands out — WASM has no GC-backed alternative
 * for linear memory, so on this platform the *default* allocation also has to be released. The
 * distinction the other platforms draw (`Arena.ofAuto` vs `Arena.ofShared`, GC vs malloc/free) does
 * not exist here; what `deterministic()` adds is the documented guarantee, which now holds.
 *
 * [threadConfined] is ignored: WASM linear memory is single-threaded.
 */
private val deterministicFactoryInstance: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = allocateOwnedLinearBuffer(size, byteOrder)

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = ByteArrayBuffer(array, byteOrder)
    }

internal actual fun deterministicBufferFactory(threadConfined: Boolean): BufferFactory = deterministicFactoryInstance

actual fun PlatformBuffer.Companion.wrapNativeAddress(
    address: Long,
    size: Int,
    byteOrder: ByteOrder,
): PlatformBuffer {
    require(address >= 0 && address <= Int.MAX_VALUE) {
        "WASM linear memory address must fit in Int range, got $address"
    }
    // Non-owning: the caller owns this address, so freeNativeMemory() must not hand it to the
    // allocator's free list.
    return LinearBuffer(address.toInt(), size, byteOrder, owned = false)
}

internal actual val emptyBufferFactory: BufferFactory get() = managedBufferFactory
