package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ChainedWriteBuffer

// UTF-8 text is reached by extension, not by a member of ReadBuffer/WriteBuffer. A member is linked into
// every implementation on Kotlin/Native whether or not anything calls it; an extension costs nothing until
// it is called. Each call makes one type check (platform) and then a final, non-virtual call into the
// concrete class's own UTF-8 body, so the SIMD / zero-allocation paths are unchanged. Wrappers (pooled
// buffers, slices) resolve to the buffer they wrap first, which also keeps their freed-buffer checks.
// Other charsets are in `buffer-text`.

/**
 * Reads [length] bytes as UTF-8 and advances the position.
 *
 * [length] is a count of **bytes**, not characters. Malformed input throws a platform
 * `CharacterCodingException` and consumes nothing; use [readText] with a [TextPolicy] to choose between
 * substitution, an exception, or a checked result. Other charsets: `buffer-text`.
 */
fun ReadBuffer.readString(length: Int): String = readUtf8StringPlatform(length)

/**
 * Reads [length] bytes as text under the given [policy].
 *
 * The result type is chosen by the policy, see [TextPolicy]. Guarantees, on every platform:
 * - identical characters for identical `(bytes, policy)` inputs: [Utf8.Lenient] substitutes
 *   U+FFFD per the WHATWG/Unicode maximal-subpart rule;
 * - rejection ([Utf8.Strict] throwing [MalformedTextException], [Utf8.Checked] returning
 *   [DecodedText.Malformed]) is atomic: position unchanged, nothing consumed;
 * - on success the position advances by exactly [length].
 *
 * Each platform decodes natively where it can, byte-for-byte equal to the reference decoder.
 * The one-argument lenient form is [readText].
 */
fun <D> ReadBuffer.readText(
    length: Int,
    policy: TextPolicy<*, D>,
): D =
    // A custom policy runs its author's decoder against the receiver itself; only built-in policies are platform-accelerated.
    if (policy is CustomTextPolicy) dispatchReadText(this, length, policy) else readTextPlatform(length, policy)

/**
 * Writes [text] as UTF-8 and advances the position by the encoded byte length.
 *
 * Insufficient remaining capacity throws [BufferOverflowException]. Other charsets: `buffer-text`.
 */
fun WriteBuffer.writeString(text: CharSequence): WriteBuffer {
    when (this) {
        is ChainedWriteBuffer -> writeUtf8Substituting(text)
        is CountingWriteBuffer -> countUtf8(text)
        else -> writeUtf8StringPlatform(text)
    }
    return this
}

/**
 * Writes [text] under the given [policy] and advances the position by the bytes written.
 *
 * The result type is chosen by the policy, see [TextPolicy]. Guarantees, on every platform:
 * - a fluent policy's `size(text)` reports exactly the bytes this call writes;
 * - identical bytes for identical `(text, policy)` inputs;
 * - rejection ([Utf8.Strict] throw, [Utf8.Checked] outcome) writes nothing (position unchanged);
 * - insufficient remaining capacity throws [BufferOverflowException], unreachable when the
 *   buffer was sized from the same policy.
 *
 * The one-argument lenient form is [writeText].
 */
fun <W> WriteBuffer.writeText(
    text: CharSequence,
    policy: TextPolicy<W, *>,
): W =
    dispatchWriteText(text, policy) { t ->
        when (this) {
            is ChainedWriteBuffer -> writeUtf8Substituting(t)
            is CountingWriteBuffer -> countUtf8(t)
            else -> writeUtf8SubstitutingPlatform(t)
        }
    }

/** Decodes the UTF-8 read of [ReadBuffer.readString] on this platform's concrete buffer. */
internal expect fun ReadBuffer.readUtf8StringPlatform(length: Int): String

/** The platform's [readText] for built-in policies (custom policies never reach it). */
internal expect fun <D> ReadBuffer.readTextPlatform(
    length: Int,
    policy: TextPolicy<*, D>,
): D

/** The platform's UTF-8 [writeString]. */
internal expect fun WriteBuffer.writeUtf8StringPlatform(text: CharSequence)

/** Writes [text] as UTF-8, substituting U+FFFD for an unpaired surrogate; returns the bytes written. */
internal expect fun WriteBuffer.writeUtf8SubstitutingPlatform(text: CharSequence): Int

/** The receiver a platform text body runs on: itself when concrete, else what a wrapper wraps. */
internal fun ReadBuffer.textTarget(): ReadBuffer = unwrapFully()

/** Same as [textTarget] for a writer; a writer that is not a [ReadBuffer] is its own target. */
internal fun WriteBuffer.textWriteTarget(): WriteBuffer = (this as? ReadBuffer)?.unwrapFully() as? WriteBuffer ?: this

// Generic bodies for a ReadBuffer/WriteBuffer no platform text body claims (a user implementation).

internal fun ReadBuffer.readUtf8StringCommon(length: Int): String {
    if (length < 0 || remaining() < length) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot read $length byte(s) at position ${position()} " +
                "(limit=${limit()}, remaining=${remaining()})",
        )
    }
    return readByteArray(length).decodeToString(throwOnInvalidSequence = true)
}

internal fun <D> ReadBuffer.readTextCommon(
    length: Int,
    policy: TextPolicy<*, D>,
): D = dispatchReadText(this, length, policy)

/** Substituting UTF-8 through [WriteBuffer.writeBytes]: correct for any writer, one staging array per call. */
internal fun WriteBuffer.writeUtf8SubstitutingCommon(text: CharSequence): Int {
    val bytes = Utf8TextEncoder.encodeSubstituting(text)
    writeBytes(bytes)
    return bytes.size
}
