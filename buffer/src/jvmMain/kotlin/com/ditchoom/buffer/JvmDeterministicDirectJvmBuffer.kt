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
}
