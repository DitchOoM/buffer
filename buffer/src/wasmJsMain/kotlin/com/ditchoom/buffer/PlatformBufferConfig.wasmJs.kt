package com.ditchoom.buffer

/**
 * Configures WASM linear memory: how much is reserved up front, and how far it may grow.
 *
 * @param initialSizeMB reserved at the first allocation (default: 16MB)
 * @param maxSizeMB ceiling across all growth steps (default: 256MB)
 * @throws IllegalStateException if called after any LinearBuffer allocation
 */
actual fun PlatformBuffer.Companion.configureWasmMemory(
    initialSizeMB: Int,
    maxSizeMB: Int,
) {
    LinearMemoryAllocator.configure(initialSizeMB, maxSizeMB)
}
