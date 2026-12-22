@file:JvmName("UnsafeMemoryJvm21")
@file:Suppress("unused", "MatchingDeclarationName") // Loaded at runtime via multi-release JAR, not referenced directly

package com.ditchoom.buffer

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout

// FFM implementation for Java 21+ of `UnsafeMemory` (shadows jvmCommonMain's sun.misc.Unsafe object via the multi-release JAR).
// No sun.misc.Unsafe: nothing here is deprecated, warns, or throws under --sun-misc-unsafe-memory-access=deny, and there is no
// theUnsafe lookup. Native byte order, like Unsafe's. The one global-scope segment has no per-access liveness check (see
// DirectUncheckedAccess.kt), so each access compiles to the same bare load or store.
private val EVERYTHING: MemorySegment = MemorySegment.NULL.reinterpret(Long.MAX_VALUE)

object UnsafeMemory {
    val isSupported: Boolean = true

    fun getByte(address: Long): Byte = EVERYTHING.get(ValueLayout.JAVA_BYTE, address)

    fun putByte(
        address: Long,
        value: Byte,
    ) = EVERYTHING.set(ValueLayout.JAVA_BYTE, address, value)

    fun getShort(address: Long): Short = EVERYTHING.get(ValueLayout.JAVA_SHORT_UNALIGNED, address)

    fun putShort(
        address: Long,
        value: Short,
    ) = EVERYTHING.set(ValueLayout.JAVA_SHORT_UNALIGNED, address, value)

    fun getInt(address: Long): Int = EVERYTHING.get(ValueLayout.JAVA_INT_UNALIGNED, address)

    fun putInt(
        address: Long,
        value: Int,
    ) = EVERYTHING.set(ValueLayout.JAVA_INT_UNALIGNED, address, value)

    fun getLong(address: Long): Long = EVERYTHING.get(ValueLayout.JAVA_LONG_UNALIGNED, address)

    fun putLong(
        address: Long,
        value: Long,
    ) = EVERYTHING.set(ValueLayout.JAVA_LONG_UNALIGNED, address, value)

    fun copyMemory(
        srcAddress: Long,
        dstAddress: Long,
        size: Long,
    ) = MemorySegment.copy(EVERYTHING, srcAddress, EVERYTHING, dstAddress, size)

    fun setMemory(
        address: Long,
        size: Long,
        value: Byte,
    ) {
        EVERYTHING.asSlice(address, size).fill(value)
    }

    fun copyMemoryToArray(
        srcAddress: Long,
        dest: ByteArray,
        destOffset: Int,
        length: Int,
    ) {
        if (length == 0) return
        MemorySegment.copy(EVERYTHING, ValueLayout.JAVA_BYTE, srcAddress, dest, destOffset, length)
    }

    fun copyMemoryFromArray(
        src: ByteArray,
        srcOffset: Int,
        dstAddress: Long,
        length: Int,
    ) {
        if (length == 0) return
        MemorySegment.copy(src, srcOffset, EVERYTHING, ValueLayout.JAVA_BYTE, dstAddress, length)
    }

    /** A direct ByteBuffer over `[address, address + capacity)`: `MemorySegment.asByteBuffer`, no constructor lookup. */
    fun wrapAsDirectByteBuffer(
        address: Long,
        capacity: Int,
    ): java.nio.ByteBuffer = MemorySegment.ofAddress(address).reinterpret(capacity.toLong()).asByteBuffer()
}
