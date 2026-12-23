package com.ditchoom.buffer

internal actual fun WriteBuffer.isPlatformMemory(): Boolean = this is LinearBuffer || this is ByteArrayBuffer
