package com.ditchoom.buffer

/**
 * Writes [text] followed by one zero byte, the layout of a C string, and advances the position by the
 * bytes written including the terminator. Returns this buffer.
 *
 * The text is encoded under [policy] exactly as [writeText] would (the same bytes on every platform, the
 * same [Utf8.Strict] rejection). The write is atomic: when the text and its terminator do not fit, or
 * the text is ill-formed under a strict policy, **nothing is written and the position does not move**.
 *
 * Size the destination with [nulTerminatedSize].
 *
 * @throws IllegalArgumentException if [text] contains U+0000: a C string cannot hold it, and writing it
 *   would silently cut the string short for whatever reads it back.
 * @throws BufferOverflowException if fewer than `nulTerminatedSize(policy)` bytes remain.
 * @throws MalformedTextException under [Utf8.Strict] for an unpaired surrogate.
 */
fun WriteBuffer.writeNulTerminated(
    text: CharSequence,
    policy: FluentTextPolicy = Utf8.Lenient,
): WriteBuffer {
    require(text.indexOf('\u0000') < 0) { "text contains U+0000, which a NUL-terminated string cannot hold" }
    // The UTF-8 worst case is 3 bytes per char (a surrogate pair is 4 bytes for 2 chars). When there is room for
    // that, the sizing pass is skipped; a custom policy has no such bound, so it always sizes.
    val boundKnown = policy === Utf8.Lenient || policy === Utf8.Strict
    if (!boundKnown || remaining() <= text.length.toLong() * UTF8_MAX_BYTES_PER_CHAR) {
        checkWriteBounds(policy.size(text) + 1)
    }
    writeText(text, policy)
    writeByte(0)
    return this
}

/**
 * The bytes [writeNulTerminated] writes for this text under [policy]: its encoded size plus the terminator.
 * Throws what `policy.size` throws, e.g. [MalformedTextException] under [Utf8.Strict].
 */
fun CharSequence.nulTerminatedSize(policy: FluentTextPolicy = Utf8.Lenient): Int = policy.size(this) + 1
