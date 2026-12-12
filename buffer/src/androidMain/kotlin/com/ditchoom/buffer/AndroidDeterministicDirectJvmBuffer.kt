package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Android-specific concrete subclass of [DeterministicDirectJvmBuffer]. Not parcelable: its memory is freed explicitly.
 */
class AndroidDeterministicDirectJvmBuffer(
    byteBuffer: ByteBuffer,
) : DeterministicDirectJvmBuffer(byteBuffer) {
    override fun slice(byteOrder: ByteOrder): PlatformBuffer =
        AndroidDeterministicSliceBuffer(
            super.byteBuffer.slice().order(byteOrder.toJava()),
            this,
        )

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkAbsoluteReadRange(offset, length)
        return AndroidDeterministicSliceBuffer(super.byteBuffer.sliceRange(offset, length).order(byteOrder.toJava()), this)
    }
}
