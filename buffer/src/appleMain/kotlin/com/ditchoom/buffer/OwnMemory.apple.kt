package com.ditchoom.buffer

internal actual fun WriteBuffer.isPlatformMemory(): Boolean =
    this is MutableDataBuffer || this is MutableDataBufferSlice || this is ByteArrayBuffer
