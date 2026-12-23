package com.ditchoom.buffer

/**
 * Whether a write into this buffer runs this library's code alone: its own memory, or a checked buffer in front of it. What is written there may be
 * lent in place; an implementation of somebody else's gets a view that ends with the write.
 */
@InternalBufferApi
fun WriteBuffer.isOwnMemory(): Boolean {
    var buffer: WriteBuffer = this
    while (buffer is CheckedBuffer) buffer = buffer.live()
    return buffer.isPlatformMemory()
}

/** Whether this is one of the classes the library's factories make on this platform. */
internal expect fun WriteBuffer.isPlatformMemory(): Boolean
