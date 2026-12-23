package com.ditchoom.buffer

/** The final classes by name: [BaseJvmBuffer] and [JvmBuffer] can be extended by anyone. */
internal actual fun WriteBuffer.isPlatformMemory(): Boolean =
    this is DirectJvmBuffer ||
        this is HeapJvmBuffer ||
        this is ParcelableSharedMemoryBuffer ||
        this is AndroidDeterministicDirectJvmBuffer ||
        this is AndroidDeterministicUnsafeJvmBuffer ||
        this is AndroidDeterministicSliceBuffer
