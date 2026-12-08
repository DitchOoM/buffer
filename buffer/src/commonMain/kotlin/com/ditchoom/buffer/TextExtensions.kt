package com.ditchoom.buffer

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
    writeUtf8StringPlatform(text)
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
): W = dispatchWriteText(text, policy) { t -> writeUtf8SubstitutingPlatform(t) }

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
@Suppress("DEPRECATION")
internal fun ReadBuffer.textTarget(): ReadBuffer {
    // A pooled buffer or a pooled slice is a PlatformBuffer whose unwrap() checks it is still live.
    var current: ReadBuffer = this
    while (current is PlatformBuffer) {
        val unwrapped = current.unwrap()
        if (unwrapped === current) break
        current = unwrapped
    }
    return current
}

/** Same as [textTarget] for a writer; a writer that is not a [ReadBuffer] is its own target. */
internal fun WriteBuffer.textWriteTarget(): WriteBuffer = (this as? ReadBuffer)?.textTarget() as? WriteBuffer ?: this

// Generic bodies for a ReadBuffer/WriteBuffer no platform text body claims (a user implementation).

internal fun ReadBuffer.readUtf8StringCommon(length: Int): String {
    if (length < 0 || remaining() < length) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot read $length byte(s) at position ${position()} " +
                "(limit=${limit()}, remaining=${remaining()})",
        )
    }
    // Decoded by this platform's own buffer rather than by a decoder of the generic path's own: a program
    // that only ever reads from this library's buffers then links one decoder, not two.
    val start = position()
    val scratch = BufferFactory.managed().allocate(length)
    try {
        scratch.write(readBytes(length))
        scratch.resetForRead()
        return scratch.readUtf8StringPlatform(length)
    } catch (e: Throwable) {
        position(start)
        throw e
    }
}

internal fun <D> ReadBuffer.readTextCommon(
    length: Int,
    policy: TextPolicy<*, D>,
): D = dispatchReadText(this, length, policy)

/** Substituting UTF-8 for any writer: encoded by this platform's own buffer into a staging buffer, then copied. */
internal fun WriteBuffer.writeUtf8SubstitutingCommon(text: CharSequence): Int {
    // UTF-16 to UTF-8 is at most three bytes a char (a surrogate pair is four bytes for two chars).
    val scratch = BufferFactory.managed().allocate(text.length * 3)
    val written = scratch.writeUtf8SubstitutingPlatform(text)
    scratch.resetForRead()
    write(scratch)
    return written
}

/**
 * A writer or wrapper kind the text extensions reach only through [TextSinks]: its code is linked into a program
 * only when that program builds one, because only its own constructor names it.
 */
internal fun interface ChainTextSink {
    /** Writes [text] as lenient UTF-8 and returns the bytes, or -1 when [writer] is not this sink's kind of writer. */
    fun writeSubstituting(
        writer: WriteBuffer,
        text: CharSequence,
    ): Int
}

/** Each slot is set by the constructor of the kind it serves and is null until a program builds one. */
internal object TextSinks {
    var chain: ChainTextSink? = null
    var counting: ChainTextSink? = null
}

/** The bytes a counter or a chain wrote for [text], or -1 when this writer is neither. */
internal fun WriteBuffer.writeUtf8Sinks(text: CharSequence): Int {
    var written = TextSinks.counting?.writeSubstituting(this, text) ?: -1
    if (written < 0) written = TextSinks.chain?.writeSubstituting(this, text) ?: -1
    return written
}

/** Substituting UTF-8 for a writer no platform text body claims: a counter, a chain or a user implementation. */
internal fun WriteBuffer.writeUtf8SubstitutingFallback(text: CharSequence): Int {
    val written = writeUtf8Sinks(text)
    return if (written >= 0) written else writeUtf8SubstitutingCommon(text)
}
