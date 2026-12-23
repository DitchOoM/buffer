@file:OptIn(ExperimentalForeignApi::class, UnsafeNumber::class, InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.cinterop.buf_mismatch
import com.ditchoom.buffer.cinterop.buf_xor_mask
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.toLong
import kotlinx.cinterop.usePinned
import platform.posix.memchr
import platform.posix.memcmp
import platform.posix.memset

/**
 * Runs [block] with the address of this buffer's byte 0, whichever memory holds it: native memory as it is, a heap array
 * pinned for the call (one pin, however long the range). [fallback] runs when the bytes are out of reach: a buffer that exposes
 * neither, an empty array, or an array that ends before byte [limit], the end of what [block] may touch. So a caller always has the shared
 * body to fall back on, and the address never leads past an array. Every native bulk call goes through here, which is what keeps one memory
 * kind from running a byte a round while another runs a SIMD word.
 *
 * Whether freed native memory is refused is the buffer's own business: on Linux `nativeAddress` itself refuses it. Apple's memory is
 * reference counted and lives as long as a buffer over it does, so there its address is good even after a free.
 */
internal inline fun <R> withRawAddress(
    native: NativeMemoryAccess?,
    managed: ManagedMemoryAccess?,
    limit: Int,
    fallback: () -> R,
    block: (Long) -> R,
): R {
    if (native != null) return block(native.nativeAddress)
    if (managed != null) {
        val array = managed.backingArray
        val at = managed.arrayOffset
        if (at < array.size && rangeFits(at, limit, array.size)) return array.usePinned { block(it.addressOf(at).toLong()) }
    }
    return fallback()
}

private fun at(address: Long): kotlinx.cinterop.CPointer<ByteVar> = address.toCPointer<ByteVar>()!!

internal actual fun ReadBuffer.contentEqualsPlatform(other: ReadBuffer): Boolean {
    val size = remaining()
    if (size != other.remaining()) return false
    if (size == 0) return true
    return regionEqualsRaw(position(), other, other.position(), size) { contentEqualsCommon(other) }
}

internal actual fun ReadBuffer.regionEqualsPlatform(
    thisOffset: Int,
    other: ReadBuffer,
    otherOffset: Int,
    length: Int,
): Boolean {
    if (length == 0) return true
    return regionEqualsRaw(thisOffset, other, otherOffset, length) { regionEqualsCommon(thisOffset, other, otherOffset, length) }
}

private inline fun ReadBuffer.regionEqualsRaw(
    thisOffset: Int,
    other: ReadBuffer,
    otherOffset: Int,
    length: Int,
    crossinline common: () -> Boolean,
): Boolean =
    withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { common() }) { a ->
        withRawAddress(other.nativeMemoryAccess, other.managedMemoryAccess, other.limit(), { common() }) { b ->
            memcmp(at(a + thisOffset), at(b + otherOffset), length.convert()) == 0
        }
    }

internal actual fun ReadBuffer.mismatchPlatform(other: ReadBuffer): Int {
    val thisRemaining = remaining()
    val otherRemaining = other.remaining()
    val minLength = minOf(thisRemaining, otherRemaining)
    if (minLength == 0) return if (thisRemaining != otherRemaining) 0 else -1
    val pos = position()
    val otherPos = other.position()
    val found =
        withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { return mismatchCommon(other) }) { a ->
            withRawAddress(other.nativeMemoryAccess, other.managedMemoryAccess, other.limit(), { return mismatchCommon(other) }) { b ->
                buf_mismatch(
                    at(a + pos).reinterpretU(),
                    at(b + otherPos).reinterpretU(),
                    minLength.convert(),
                ).toInt()
            }
        }
    if (found != -1) return found
    return if (thisRemaining != otherRemaining) minLength else -1
}

private fun kotlinx.cinterop.CPointer<ByteVar>.reinterpretU(): kotlinx.cinterop.CPointer<UByteVar> = reinterpret()

internal actual fun ReadBuffer.indexOfBytePlatform(byte: Byte): Int {
    val size = remaining()
    if (size == 0) return -1
    val pos = position()
    return withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { indexOfByteCommon(byte) }) { a ->
        val start = at(a + pos)
        val hit = memchr(start, byte.toInt(), size.convert())
        if (hit == null) -1 else (hit.toLong() - start.toLong()).toInt()
    }
}

internal actual fun WriteBuffer.fillPlatform(value: Byte): WriteBuffer {
    val count = remaining()
    if (count == 0) return this
    val pos = position()
    val done =
        withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { false }) { a ->
            memset(at(a + pos), value.toInt(), count.convert())
            true
        }
    if (!done) return fillCommon(value)
    position(limit())
    return this
}

internal actual fun ReadWriteBuffer.xorMaskPlatform(
    mask: Int,
    maskOffset: Int,
) {
    if (mask == 0) return
    val size = remaining()
    if (size == 0) return
    val pos = position()
    // The mask Int is big-endian (byte 0 = MSB); native memory is little-endian, so the swap makes the first byte of the
    // C mask the first byte to XOR.
    val nativeMask = mask.reverseBytes().toUInt()
    val done =
        withRawAddress(nativeMemoryAccess, managedMemoryAccess, limit(), { false }) { a ->
            buf_xor_mask(at(a + pos).reinterpretU(), size.convert(), nativeMask, maskOffset.convert())
            true
        }
    if (!done) xorMaskCommon(mask, maskOffset)
}
