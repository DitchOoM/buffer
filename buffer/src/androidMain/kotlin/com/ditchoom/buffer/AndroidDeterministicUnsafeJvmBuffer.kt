package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Android-specific concrete subclass of [DeterministicUnsafeJvmBuffer].
 */
class AndroidDeterministicUnsafeJvmBuffer private constructor(
    byteBuffer: ByteBuffer,
    unsafeAddress: Long,
) : DeterministicUnsafeJvmBuffer(byteBuffer, unsafeAddress) {
    override fun sliceImpl(byteOrder: ByteOrder): PlatformBuffer =
        AndroidDeterministicSliceBuffer(
            super.byteBuffer.slice().order(byteOrder.toJava()),
            this,
        )

    override fun sliceRangeImpl(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer =
        AndroidDeterministicSliceBuffer(
            super.byteBuffer.sliceRange(offset, length).order(byteOrder.toJava()),
            this,
        )

    companion object {
        fun allocate(
            size: Int,
            byteOrder: ByteOrder,
        ): AndroidDeterministicUnsafeJvmBuffer {
            val address = UnsafeAllocator.allocateMemory(size.toLong())
            try {
                UnsafeMemory.setMemory(address, size.toLong(), 0)
                val byteBuffer = JniDirectByteBufferAllocator.newDirectByteBuffer(address, size)
                byteBuffer.order(byteOrder.toJava())
                return AndroidDeterministicUnsafeJvmBuffer(byteBuffer, address)
                // Any failure (including Errors/OOM) must free the just-allocated native memory
                // before the original Throwable propagates unchanged.
            } catch (
                @Suppress("TooGenericExceptionCaught") e: Throwable,
            ) {
                UnsafeAllocator.freeMemory(address)
                throw e
            }
        }
    }
}
