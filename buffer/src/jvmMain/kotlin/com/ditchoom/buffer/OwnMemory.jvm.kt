package com.ditchoom.buffer

/** The final classes by name: [BaseJvmBuffer] can be extended by anyone. */
internal actual fun WriteBuffer.isPlatformMemory(): Boolean =
    this is DirectJvmBuffer ||
        this is HeapJvmBuffer ||
        this is JvmBuffer ||
        this is JvmDeterministicDirectJvmBuffer ||
        this is JvmDeterministicSliceBuffer ||
        isForeignMemoryBuffer(this)
