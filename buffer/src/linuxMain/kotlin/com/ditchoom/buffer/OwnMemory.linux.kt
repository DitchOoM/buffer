package com.ditchoom.buffer

internal actual fun WriteBuffer.isPlatformMemory(): Boolean = this is NativeBuffer || this is NativeBufferSlice || this is ByteArrayBuffer
