package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * Android-specific concrete subclass of [DeterministicSliceBuffer].
 */
class AndroidDeterministicSliceBuffer : DeterministicSliceBuffer {
    constructor(byteBuffer: ByteBuffer, isParentFreed: () -> Boolean) : super(byteBuffer, isParentFreed)

    internal constructor(byteBuffer: ByteBuffer, parent: BaseJvmBuffer) : super(byteBuffer, parent)

    override fun slice(byteOrder: ByteOrder): PlatformBuffer =
        AndroidDeterministicSliceBuffer(
            byteBuffer.slice().order(byteOrder.toJava()),
            this,
        )

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkAbsoluteReadRange(offset, length)
        return AndroidDeterministicSliceBuffer(byteBuffer.sliceRange(offset, length).order(byteOrder.toJava()), this)
    }
}
