package com.ditchoom.buffer

/** Marks what is public only so this library's own modules can share it: it may change or go in any release. */
@RequiresOptIn(
    message = "Internal to the buffer library: it may change or go in any release.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class InternalBufferApi

/**
 * For a [PlatformBuffer] that wraps another one (a pooled buffer or slice): [wrapped] is the buffer it wraps, and it
 * throws when the wrapper has been released. [unwrapFully] and the text extensions peel wrappers through it.
 */
@InternalBufferApi
interface BufferWrapper {
    fun wrapped(): PlatformBuffer
}

/**
 * For a [WriteBuffer] that keeps its bytes in another buffer: text written to it is encoded straight into that buffer by
 * the platform's own UTF-8 encoder, in one call. This is a speed-up only. Without it, a [WriteBuffer] that is not a
 * [PlatformBuffer] still takes text with no allocation and the same bytes, one [WriteBuffer.writeByte] at a time, so a
 * wrapper (a delegating writer, a counting or chaining writer, a codec's growing writer) needs nothing from this interface
 * and no staging buffer of its own. It stays internal because its contract (room for 3 bytes a char, the position moved by
 * writing to the returned buffer) ties it to how this library encodes.
 *
 * Both functions return the buffer that stores this one's bytes, at this one's position and with room for the text's worst
 * case, 3 bytes a char, which is never measured: a pass over the text before the encode costs more than it saves.
 * Writing to it must move this buffer's position too.
 */
@InternalBufferApi
interface TextForwarding {
    /** For [writeText]. */
    fun textDestination(text: CharSequence): WriteBuffer

    /** For [writeString]. */
    fun stringDestination(text: CharSequence): WriteBuffer
}
