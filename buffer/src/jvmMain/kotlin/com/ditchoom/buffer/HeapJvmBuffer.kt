package com.ditchoom.buffer

import java.nio.Buffer
import java.nio.ByteBuffer

/**
 * JVM buffer backed by a heap ByteBuffer with managed memory access support.
 *
 * This class provides access to the underlying ByteArray for:
 * - Serialization libraries that work directly with ByteArray
 * - Zero-copy interop with APIs expecting ByteArray input
 */
class HeapJvmBuffer(
    byteBuffer: ByteBuffer,
) : BaseJvmBuffer(byteBuffer),
    ManagedMemoryAccess {
    init {
        require(byteBuffer.hasArray()) { "HeapJvmBuffer requires a heap ByteBuffer with backing array" }
    }

    override val backingArray: ByteArray get() = byteBuffer.array()

    override val arrayOffset: Int get() = (byteBuffer as Buffer).arrayOffset()

    // ktlint (no .editorconfig) collapses this expression body onto one line, so it cannot be wrapped.
    @Suppress("MaxLineLength")
    override fun slice(byteOrder: ByteOrder): HeapJvmBuffer = HeapJvmBuffer(byteBuffer.slice().order(byteOrder.toJava()))

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): HeapJvmBuffer {
        checkAbsoluteReadRange(offset, length)
        return HeapJvmBuffer(byteBuffer.sliceRange(offset, length).order(byteOrder.toJava()))
    }
}
