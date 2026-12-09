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
 * For a [WriteBuffer] that keeps its bytes in another buffer: text written to it is encoded straight into that buffer by
 * the platform's own UTF-8 encoder. Without it, a [WriteBuffer] that is not a [PlatformBuffer] gets a staging copy.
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
