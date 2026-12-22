@file:Suppress("DEPRECATION")

package com.ditchoom.buffer

/**
 * Interface for buffers that provide direct access to native memory.
 *
 * This enables zero-copy interop with native code, FFI, and other runtimes:
 * - **WASM**: Linear memory offset for JS interop via DataView
 * - **JVM**: DirectByteBuffer address for NIO/FFM
 * - **Apple**: Pointer address for C interop
 * - **JS**: ArrayBuffer byte offset for WebGL, fetch, etc.
 *
 * Example usage:
 * ```kotlin
 * BufferFactory.deterministic().allocate(1024.bytes).use { buffer ->
 *     buffer.nativeMemoryAccess?.let { native ->
 *         passToNativeCode(native.nativeAddress, native.nativeSize)
 *     }
 * } // freed here, after the native code is done with the address
 * ```
 */
interface NativeMemoryAccess {
    /**
     * The native memory address or offset for this buffer.
     *
     * Platform-specific meanings:
     * - **WASM**: Offset in linear memory (use with `Pointer` or JS `DataView`)
     * - **JVM**: Direct buffer address (use with Unsafe or FFM `MemorySegment`)
     * - **Apple**: Pointer address (use with `CPointer`)
     * - **JS**: Byte offset within the ArrayBuffer
     *
     * An address keeps nothing alive. It is valid while the buffer is reachable and not freed, so the buffer has to stay in use
     * until the last access through the address: free it afterwards (`use { }` does), or, for a garbage-collected buffer on the
     * JVM, call `java.lang.ref.Reference.reachabilityFence(buffer)` after that access. A local variable that is not read again
     * does not keep the buffer reachable.
     */
    val nativeAddress: Long

    /**
     * The size of the native memory region in bytes.
     *
     * Uses Long for compatibility with Java FFM (Foreign Function & Memory API)
     * which uses long for memory segment sizes.
     */
    val nativeSize: Long
}

/**
 * Returns this buffer's [NativeMemoryAccess] if it supports direct native memory access,
 * or null if it doesn't (e.g., heap-allocated buffers).
 *
 * This is useful for checking if a buffer can be passed to native code without copying.
 * Unwraps pooled buffers and TrackedSlice wrappers to reach the underlying platform buffer.
 *
 * Example, with a buffer that `use` frees once the native code is done (see [NativeMemoryAccess.nativeAddress] for how long the
 * address is valid):
 * ```kotlin
 * BufferFactory.deterministic().allocate(1024.bytes).use { buffer ->
 *     buffer.nativeMemoryAccess?.let { native ->
 *         passToNativeCode(native.nativeAddress, native.nativeSize)
 *     } ?: run {
 *         // Fallback: copy to a native buffer
 *     }
 * }
 * ```
 */
val ReadBuffer.nativeMemoryAccess: NativeMemoryAccess?
    get() {
        if (this is NativeMemoryAccess) return this
        return unwrapFully() as? NativeMemoryAccess
    }

/**
 * Extension for WriteBuffer to access native memory if available.
 * Unwraps pooled buffers to reach the underlying platform buffer.
 */
val WriteBuffer.nativeMemoryAccess: NativeMemoryAccess?
    get() {
        if (this is NativeMemoryAccess) return this
        if (this is ReadBuffer) return unwrapFully() as? NativeMemoryAccess
        return null
    }

/**
 * Extension for ReadWriteBuffer to access native memory if available.
 * Resolves ambiguity between ReadBuffer and WriteBuffer extensions for
 * read/write buffers (e.g. pool-acquired buffers) that aren't statically
 * typed as PlatformBuffer.
 */
val ReadWriteBuffer.nativeMemoryAccess: NativeMemoryAccess?
    get() {
        if (this is NativeMemoryAccess) return this
        return unwrapFully() as? NativeMemoryAccess
    }

/**
 * Extension for PlatformBuffer to access native memory if available.
 * Resolves ambiguity between ReadBuffer and WriteBuffer extensions.
 */
val PlatformBuffer.nativeMemoryAccess: NativeMemoryAccess?
    get() {
        if (this is NativeMemoryAccess) return this
        return unwrapFully() as? NativeMemoryAccess
    }

/**
 * Interface for buffers backed by a Kotlin-managed ByteArray.
 *
 * This enables zero-copy access to the underlying ByteArray for:
 * - Serialization libraries that work directly with ByteArray
 * - Interop with APIs expecting ByteArray input
 * - Efficient bulk data transfer without intermediate copies
 *
 * Example usage:
 * ```kotlin
 * val buffer = BufferFactory.managed().allocate(1024.bytes)
 * buffer.managedMemoryAccess?.let { managed ->
 *     val array = managed.backingArray
 *     val offset = managed.arrayOffset
 *     // Use array directly for serialization, etc.
 * }
 * ```
 */
interface ManagedMemoryAccess {
    /**
     * The underlying ByteArray backing this buffer.
     *
     * Modifications to this array are reflected in the buffer and vice versa.
     * Use [arrayOffset] to find the start of valid data within the array.
     */
    val backingArray: ByteArray

    /**
     * The offset within [backingArray] where this buffer's data begins.
     *
     * For most buffers this is 0, but slices may have non-zero offsets.
     */
    val arrayOffset: Int
}

/**
 * Returns this buffer's [ManagedMemoryAccess] if it's backed by a Kotlin ByteArray,
 * or null if it uses native memory (e.g., direct buffers, linear memory).
 * Unwraps pooled buffers and TrackedSlice wrappers to reach the underlying platform buffer.
 *
 * Example:
 * ```kotlin
 * val buffer = BufferFactory.Default.wrap(byteArrayOf(1, 2, 3))
 * buffer.managedMemoryAccess?.let { managed ->
 *     // Direct access to backing array
 *     managed.backingArray[managed.arrayOffset] = 42
 * }
 * ```
 */
val ReadBuffer.managedMemoryAccess: ManagedMemoryAccess?
    get() {
        if (this is ManagedMemoryAccess) return this
        return unwrapFully() as? ManagedMemoryAccess
    }

/**
 * Extension for WriteBuffer to access managed memory if available.
 * Unwraps pooled buffers to reach the underlying platform buffer.
 */
val WriteBuffer.managedMemoryAccess: ManagedMemoryAccess?
    get() {
        if (this is ManagedMemoryAccess) return this
        if (this is ReadBuffer) return unwrapFully() as? ManagedMemoryAccess
        return null
    }

/**
 * Extension for ReadWriteBuffer to access managed memory if available.
 * Resolves ambiguity between ReadBuffer and WriteBuffer extensions for
 * read/write buffers (e.g. pool-acquired buffers) that aren't statically
 * typed as PlatformBuffer.
 */
val ReadWriteBuffer.managedMemoryAccess: ManagedMemoryAccess?
    get() {
        if (this is ManagedMemoryAccess) return this
        return unwrapFully() as? ManagedMemoryAccess
    }

/**
 * Extension for PlatformBuffer to access managed memory if available.
 * Resolves ambiguity between ReadBuffer and WriteBuffer extensions.
 */
val PlatformBuffer.managedMemoryAccess: ManagedMemoryAccess?
    get() {
        if (this is ManagedMemoryAccess) return this
        return unwrapFully() as? ManagedMemoryAccess
    }

/**
 * Interface for buffers backed by shared memory that can be accessed across
 * processes or threads.
 *
 * Platform-specific implementations:
 * - **Android**: Uses `SharedMemory` (API 27+) for zero-copy IPC via Parcelable
 * - **JS**: Uses `SharedArrayBuffer` for cross-worker communication
 * - **JVM/Apple/WASM/Linux**: Falls back to Direct allocation (no cross-process sharing)
 *
 * Example usage:
 * ```kotlin
 * val buffer = BufferFactory.shared().allocate(1024.bytes)
 * if (buffer.sharedMemoryAccess?.isShared == true) {
 *     // Buffer can be shared across processes/workers
 * }
 * ```
 */
interface SharedMemoryAccess {
    /**
     * Whether this buffer is backed by actual shared memory.
     *
     * Returns `true` if the buffer uses platform-specific shared memory:
     * - Android: SharedMemory (API 27+)
     * - JS: SharedArrayBuffer (requires CORS headers)
     *
     * Returns `false` if shared memory allocation failed and fell back to
     * direct allocation, or if the platform doesn't support shared memory.
     */
    val isShared: Boolean
}

/**
 * Returns this buffer's [SharedMemoryAccess] if it was allocated with shared memory support,
 * or null if it wasn't.
 *
 * Note: Even if non-null, check [SharedMemoryAccess.isShared] to verify if the buffer
 * is actually backed by shared memory (allocation may have fallen back to direct).
 */
val ReadBuffer.sharedMemoryAccess: SharedMemoryAccess?
    get() {
        if (this is SharedMemoryAccess) return this
        return unwrapFully() as? SharedMemoryAccess
    }

/**
 * Wraps an externally-owned native memory address as a readable/writable [PlatformBuffer].
 *
 * The returned buffer does **not** own the memory — the caller must ensure the memory
 * remains valid for the buffer's lifetime. No cleanup is performed on GC or close.
 *
 * The returned buffer implements [NativeMemoryAccess] with the given [address] and [size].
 *
 * Use this to write directly into memory owned by another system (e.g., a locked
 * Android HardwareBuffer, an mmap region, a Skia surface, or an io_uring buffer):
 *
 * ```kotlin
 * val gpuAddr = lockHardwareBuffer(hwBuffer)
 * val dst = PlatformBuffer.wrapNativeAddress(gpuAddr, pixelSize)
 * decompressor.decompress(compressedSlice).forEach { dst.write(it) }
 * unlockHardwareBuffer(hwBuffer)
 * ```
 *
 * Platform behavior:
 * - **JVM 21+**: FFM `MemorySegment.ofAddress()` → DirectByteBuffer
 * - **JVM < 21 / Android**: Unsafe reflection to create DirectByteBuffer
 * - **Apple**: `NSMutableData(bytesNoCopy:freeWhenDone:false)` — zero-copy, non-owning
 * - **Linux**: `NativeBuffer` wrapping a `CPointer` — non-owning
 * - **WASM**: [address] is a linear memory offset → `LinearBuffer`
 * - **JS**: Throws [UnsupportedOperationException] (no raw pointer concept)
 *
 * @param address The native memory address (or WASM linear memory offset) to wrap
 * @param size The size of the memory region in bytes
 * @param byteOrder The byte order for multi-byte operations
 * @return A [PlatformBuffer] backed by the given native memory
 */
expect fun PlatformBuffer.Companion.wrapNativeAddress(
    address: Long,
    size: Int,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): PlatformBuffer

/**
 * Convenience extension on [BufferFactory.Companion] for [PlatformBuffer.Companion.wrapNativeAddress].
 */
fun BufferFactory.Companion.wrapNativeAddress(
    address: Long,
    size: Int,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): PlatformBuffer = PlatformBuffer.wrapNativeAddress(address, size, byteOrder)

// =============================================================================
// Accessing Platform-Specific Native Buffer Objects
// =============================================================================
//
// When you need the actual platform-native buffer object (not just the address),
// cast to the platform-specific implementation class:
//
// **JVM/Android** - Get `java.nio.ByteBuffer`:
// ```kotlin
// val buffer = BufferFactory.Default.allocate(1024.bytes)
// val byteBuffer: ByteBuffer = (buffer.unwrapFully() as BaseJvmBuffer).byteBuffer
// // Use with NIO channels, memory-mapped files, etc.
// ```
//
// **Apple (iOS/macOS)** - Get `NSMutableData`:
// ```kotlin
// val buffer = BufferFactory.Default.allocate(1024.bytes)
// val nsData: NSMutableData = (buffer.unwrapFully() as MutableDataBuffer).data
// // Use with Foundation APIs, file I/O, etc.
// ```
//
// **JavaScript** - Get `Int8Array`:
// ```kotlin
// val buffer = BufferFactory.Default.allocate(1024.bytes)
// val int8Array: Int8Array = (buffer.unwrapFully() as JsBuffer).buffer
// // Use with WebGL, fetch, WebSockets, etc.
// ```
//
// **WASM** - Get linear memory offset for JS interop:
// ```kotlin
// val buffer = BufferFactory.Default.allocate(1024.bytes)
// val linearBuffer = buffer.unwrapFully() as LinearBuffer
// val offset = linearBuffer.baseOffset + linearBuffer.position()
// // Create JS DataView: new DataView(wasmMemory.buffer, offset, size)
// ```
//
// **Linux** - Get native buffer:
// ```kotlin
// val buffer = BufferFactory.Default.allocate(1024.bytes)
// val nativeBuffer = buffer.unwrapFully() as NativeBuffer
// ```
//
// For pointer-based interop (FFI, JNI, C interop), use [NativeMemoryAccess]:
// ```kotlin
// buffer.nativeMemoryAccess?.let { native ->
//     val address: Long = native.nativeAddress
//     val size: Long = native.nativeSize
// }
// ```
