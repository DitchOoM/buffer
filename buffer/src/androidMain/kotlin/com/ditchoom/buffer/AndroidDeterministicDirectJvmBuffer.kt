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
}
