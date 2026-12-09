package com.ditchoom.buffer.pool

/**
 * How [ChainedWriteBuffer] writes bytes into a link backed by native memory.
 *
 * - [Address]: one `Unsafe` store per byte at the link's address.
 * - [Indexed]: the link's own indexed set, per byte; numbers through its own writes.
 * - [Staged]: text is encoded into a heap stage and copied in bulk; other bytes as [Indexed].
 */
internal enum class NativeLinkWrites { Address, Indexed, Staged }

/** The fastest [NativeLinkWrites] measured on this runtime. */
internal expect val runtimeNativeLinkWrites: NativeLinkWrites
