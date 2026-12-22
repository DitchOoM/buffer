package com.ditchoom.buffer

/**
 * Hands [block] the native address and length of this buffer's `[position(), limit())`, for a call into
 * native code (a system call, an FFI downcall, a C library) that wants a pointer and a size. **Neither
 * [position] nor [limit] moves**; consuming the bytes is the caller's to record afterwards.
 *
 * Where the address comes from, cheapest first:
 * - **native memory** ([nativeMemoryAccess]): the buffer's own memory, zero-copy;
 * - **a backing array on a platform that can pin one** (Kotlin/Native): the array, pinned for the block,
 *   zero-copy;
 * - **anything else** (a heap buffer on the JVM, a composite or wrapped view with neither): the window is
 *   *staged*, copied into a short-lived native scratch buffer that is freed when [block] returns.
 *
 * In the first two the address is the buffer's real memory, so [block] may read it and write it. In the
 * third it is a snapshot: [block] must only read it, and anything it writes there is lost. Receive into a
 * buffer that has native memory, or a backing array on Kotlin/Native.
 *
 * **Lifetime.** The address is valid only until [block] returns: the buffer is kept reachable until then, also while [block] is
 * suspended and when the caller has no other use for it. The buffer must not be freed, pooled or released during it. [block] is inlined, so it may call suspending functions when the caller is
 * suspending: the pin or the scratch is held across the suspension, and released when the block ends, even
 * on exception or cancellation. A kernel that still owns the memory after a cancelled call (io_uring) is
 * the caller's to wait out before the block is left.
 *
 * Allocation-free for native memory and pinned arrays; one scratch allocation and one copy for the staged
 * case. [length] is `remaining()` and may be 0; an empty window on a buffer with no native memory is handed
 * address 0 (never dereferenced, nothing staged, no array element touched).
 *
 * On the JVM the address of a direct buffer is read reflectively and needs `--add-opens java.base/java.nio=ALL-UNNAMED`
 * (or the FFM tier on JDK 21+); without it the call throws, as `nativeMemoryAccess.nativeAddress` does.
 *
 * On JS the "address" of an array-backed buffer is a byte offset into its `ArrayBuffer`, not a pointer.
 *
 * ```kotlin
 * val sent = buffer.withNativeAddress { address, length -> send(fd, address.toCPointer<ByteVar>(), length) }
 * buffer.position(buffer.position() + sent)
 * ```
 */
inline fun <R> ReadBuffer.withNativeAddress(block: (address: Long, length: Int) -> R): R {
    val length = remaining()
    val native = nativeMemoryAccess
    if (native != null) {
        try {
            return block(native.nativeAddress + position(), length)
        } finally {
            keepReachable(this)
        }
    }
    // An empty window owns no byte, and at the end of an array the element to pin does not exist.
    if (length == 0) return block(0L, 0)
    val managed = managedMemoryAccess
    if (managed != null && arraysCanBePinned) {
        return usePinnedAddress(managed.backingArray, managed.arrayOffset + position()) { address -> block(address, length) }
    }
    return withStagedNativeCopy(length, block)
}

/** The staged case of [withNativeAddress]: a native scratch holding a copy of `[position(), limit())`. */
@PublishedApi
internal inline fun <R> ReadBuffer.withStagedNativeCopy(
    length: Int,
    block: (address: Long, length: Int) -> R,
): R {
    val scratch = BufferFactory.deterministic().allocate(maxOf(length, 1).bytes)
    try {
        scratch.write(this, position(), length)
        return block(scratch.nativeMemoryAccess!!.nativeAddress, length)
    } finally {
        scratch.freeNativeMemory()
    }
}

/** True where a backing array can be pinned for a native call without copying (Kotlin/Native). */
@PublishedApi
internal expect val arraysCanBePinned: Boolean

/** Runs [block] with the address of `array[offset]`, pinned until it returns. Only where [arraysCanBePinned]. */
@PublishedApi
internal expect inline fun <R> usePinnedAddress(
    array: ByteArray,
    offset: Int,
    block: (address: Long) -> R,
): R

/**
 * A last use of [owner]: it and the memory it owns are not collected before this call. An address does not keep its buffer alive,
 * and a runtime may collect an object that no later code uses while the code that got its address still runs.
 */
@PublishedApi
internal expect fun keepReachable(owner: Any)
