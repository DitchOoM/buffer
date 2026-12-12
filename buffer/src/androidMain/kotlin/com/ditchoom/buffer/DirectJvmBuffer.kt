package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * JVM buffer backed by a direct ByteBuffer with native memory access support.
 *
 * This class provides access to the native memory address for use with:
 * - Java NIO channels
 * - JNI/FFI native code
 * - Memory-mapped files
 *
 * On Android 33+, uses MethodHandle for faster address lookup.
 */
class DirectJvmBuffer(
    byteBuffer: ByteBuffer,
) : JvmBuffer(byteBuffer),
    NativeMemoryAccess {
    init {
        require(byteBuffer.isDirect) { "DirectJvmBuffer requires a direct ByteBuffer" }
    }

    /**
     * The native memory address of the direct ByteBuffer.
     * This address can be used for JNI/FFI interop.
     */
    override val nativeAddress: Long by lazy { getDirectBufferAddress(byteBuffer) }

    /**
     * The size of the native memory region in bytes.
     */
    override val nativeSize: Long get() = capacity.toLong()

    // ktlint (no .editorconfig) collapses this expression body onto one line, so it cannot be wrapped.
    @Suppress("MaxLineLength")
    override fun slice(byteOrder: ByteOrder): DirectJvmBuffer = DirectJvmBuffer(byteBuffer.slice().order(byteOrder.toJava()))

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): DirectJvmBuffer {
        checkAbsoluteReadRange(offset, length)
        return DirectJvmBuffer(byteBuffer.sliceRange(offset, length).order(byteOrder.toJava()))
    }
}
