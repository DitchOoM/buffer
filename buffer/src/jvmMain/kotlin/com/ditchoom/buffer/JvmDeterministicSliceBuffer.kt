package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * JVM-specific concrete subclass of [DeterministicSliceBuffer].
 */
internal class JvmDeterministicSliceBuffer(
    byteBuffer: ByteBuffer,
    parent: BaseJvmBuffer,
) : DeterministicSliceBuffer(byteBuffer, parent) {
    override fun slice(byteOrder: ByteOrder): PlatformBuffer =
        JvmDeterministicSliceBuffer(
            byteBuffer.slice().order(byteOrder.toJava()),
            this,
        )

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkAbsoluteReadRange(offset, length)
        return JvmDeterministicSliceBuffer(byteBuffer.sliceRange(offset, length).order(byteOrder.toJava()), this)
    }
}
