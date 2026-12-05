package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * JVM-specific concrete subclass of [DeterministicSliceBuffer].
 * On JVM, Parcelable is an empty interface so no additional methods are needed.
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
}
