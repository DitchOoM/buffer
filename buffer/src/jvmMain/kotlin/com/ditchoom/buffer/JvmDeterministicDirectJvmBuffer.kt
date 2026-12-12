package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * JVM-specific concrete subclass of [DeterministicDirectJvmBuffer].
 */
internal class JvmDeterministicDirectJvmBuffer(
    byteBuffer: ByteBuffer,
) : DeterministicDirectJvmBuffer(byteBuffer) {
    override fun slice(byteOrder: ByteOrder): PlatformBuffer =
        JvmDeterministicSliceBuffer(
            super.byteBuffer.slice().order(byteOrder.toJava()),
            this,
        )

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkAbsoluteReadRange(offset, length)
        return JvmDeterministicSliceBuffer(super.byteBuffer.sliceRange(offset, length).order(byteOrder.toJava()), this)
    }
}
