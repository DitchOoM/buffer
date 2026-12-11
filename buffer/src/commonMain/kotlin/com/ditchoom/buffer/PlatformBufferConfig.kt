package com.ditchoom.buffer

/**
 * Platform-specific buffer configuration.
 *
 * Call [configureWasmMemory] at app startup to size WASM linear memory. It must run before the first
 * direct allocation — once the pool is initialized the settings are fixed for the process.
 *
 * ```kotlin
 * // At app startup:
 * PlatformBuffer.configureWasmMemory(initialSize = 8.MiB, maxSize = 512.MiB)
 * ```
 *
 * [initialSize] is reserved up front; the pool grows from there in steps as needed, so it is a
 * starting point rather than a ceiling. [maxSize] is the ceiling: growth stops there and allocation
 * fails with a diagnostic, instead of climbing until the engine gives out and takes the page with it.
 * Raise it for workloads that genuinely hold more than 256 MiB of direct buffers at once; lower it to
 * surface an unreleased-buffer leak sooner.
 *
 * On non-WASM platforms, this is a no-op.
 */
expect fun PlatformBuffer.Companion.configureWasmMemory(
    initialSize: ByteCount,
    maxSize: ByteCount,
)
