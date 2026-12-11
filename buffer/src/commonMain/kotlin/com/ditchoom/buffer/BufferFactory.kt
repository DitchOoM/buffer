package com.ditchoom.buffer

/**
 * Encodes this string as UTF-8 into a fresh [ReadBuffer]. For another charset, use `toReadBuffer(charset)`
 * from `buffer-text`.
 *
 * Defaults to [BufferFactory.managed] because the backing buffer is dropped without an
 * explicit free (only its slice is returned): on platforms whose default factory hands
 * out owning native buffers (Linux `NativeBuffer`, large Android allocations), a
 * native-memory default would leak the staging allocation. Pass a [factory] explicitly
 * to control the allocation — with an owning factory the caller is responsible for the
 * backing memory's lifetime.
 */
fun String.toReadBuffer(factory: BufferFactory = BufferFactory.managed()): ReadBuffer {
    if (this == "") {
        return ReadBuffer.EMPTY_BUFFER
    }

    val buffer = factory.allocate((length * UTF8_MAX_BYTES_PER_CHAR).bytes)
    buffer.writeString(this)
    buffer.resetForRead()
    return buffer.slice()
}
