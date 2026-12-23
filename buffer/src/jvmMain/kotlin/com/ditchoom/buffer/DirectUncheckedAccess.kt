package com.ditchoom.buffer

import java.nio.ByteBuffer

// Unchecked native reads for direct buffers, addressed absolutely (the caller has already range-checked
// the window — see ReadBuffer.getUnchecked). These bypass DirectByteBuffer.get(), whose
// ScopedMemoryAccess path runs a per-access session-liveness check (MemorySessionImpl.checkValidStateRaw)
// that the JIT cannot hoist out of a hot scan loop — ~20% of a direct/mmap scan on JDK 21+.
//
// MRJAR: this sun.misc.Unsafe implementation is used on JVM 17-20 (FFM does not exist there). On JDK 21+
// it is shadowed by the FFM version in jvm21Main, which needs neither Unsafe nor any --add-opens. Both
// read in native byte order; callers adjust for the buffer's byteOrder.
internal fun directGetByte(address: Long): Byte = UnsafeMemory.getByte(address)

internal fun directGetLong(address: Long): Long = UnsafeMemory.getLong(address)

// Unchecked native write mirror of directGetByte, used by encodeUtf8ToNative to emit UTF-8 straight
// to the destination without DirectByteBuffer.put(byte)'s per-byte session-liveness check.
internal fun directPutByte(
    address: Long,
    value: Byte,
): Unit = UnsafeMemory.putByte(address, value)

// See UncheckedLongAccess.kt. The address resolves through Buffer.address (needs --add-opens on 9-20).
@Suppress("SwallowedException")
internal actual fun uncheckedBaseAddress(buffer: ByteBuffer): Long =
    if (!buffer.isDirect || !UnsafeMemory.isSupported) {
        0L
    } else {
        try {
            getDirectBufferAddress(buffer.duplicate().also { (it as java.nio.Buffer).position(0) })
        } catch (unavailable: UnsupportedOperationException) {
            // Buffer.address is not open to us: the ByteBuffer path stays in use.
            0L
        }
    }

internal actual fun uncheckedGetLong(address: Long): Long = UnsafeMemory.getLong(address)

internal actual fun uncheckedPutLong(
    address: Long,
    value: Long,
): Unit = UnsafeMemory.putLong(address, value)
