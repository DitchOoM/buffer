package com.ditchoom.buffer

/**
 * Configures WASM linear memory: how much is reserved up front, and how far it may grow.
 *
 * The allocator sizes memory in whole MiB, so both counts are rounded down to a MiB boundary; a
 * count below one MiB as initial size is rejected by the allocator.
 *
 * @param initialSize reserved at the first allocation (default: 16 MiB)
 * @param maxSize ceiling across all growth steps (default: 256 MiB)
 * @throws IllegalStateException if called after any LinearBuffer allocation
 */
actual fun PlatformBuffer.Companion.configureWasmMemory(
    initialSize: ByteCount,
    maxSize: ByteCount,
) {
    // Whole MiB, back through ByteCount so a count beyond Int MiB throws instead of truncating.
    LinearMemoryAllocator.configure(
        initialSize.inWholeMiB.MiB.toIntOrThrow(),
        maxSize.inWholeMiB.MiB.toIntOrThrow(),
    )
}
