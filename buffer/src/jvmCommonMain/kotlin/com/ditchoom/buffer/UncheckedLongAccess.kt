package com.ditchoom.buffer

import java.nio.ByteBuffer

// Native-order 8-byte loads and stores at absolute addresses, for byte-wise bulk loops (xorMask,
// xorMaskCopy) on direct buffers. DirectByteBuffer.getLong/putLong re-read the buffer's order, limit
// and session on every access, which the JIT cannot fold for a buffer it did not just allocate.
//
// MRJAR: the jvmMain actuals use sun.misc.Unsafe (JDK 17-20); jvm21Main shadows them with a
// global-scope FFM segment (no Unsafe, no --add-opens). Android has no such path: its base is 0.

/**
 * Address of [buffer]'s index 0 when this runtime can load and store at it unchecked, else 0 (heap
 * buffers; JDK 9-20 without `--add-opens java.base/java.nio`; Android). A real mapping is never at 0.
 */
internal expect fun uncheckedBaseAddress(buffer: ByteBuffer): Long

/** The 8 bytes at [address], in native byte order. Only for an address [uncheckedBaseAddress] gave. */
internal expect fun uncheckedGetLong(address: Long): Long

/** Stores [value] at [address] in native byte order. Only for an address [uncheckedBaseAddress] gave. */
internal expect fun uncheckedPutLong(
    address: Long,
    value: Long,
)
