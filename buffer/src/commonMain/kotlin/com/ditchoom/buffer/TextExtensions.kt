package com.ditchoom.buffer

// UTF-8 text is reached by extension, not by a member of ReadBuffer/WriteBuffer. A member is linked into
// every implementation on Kotlin/Native whether or not anything calls it; an extension costs nothing until
// it is called. Each call makes one type check (platform) and then a final, non-virtual call into the
// concrete class's own UTF-8 body, so the SIMD / zero-allocation paths are unchanged. Wrappers (pooled
// buffers, slices) resolve to the buffer they wrap first, which also keeps their freed-buffer checks.
// Other charsets are in `buffer-text`.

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
 * A custom policy runs its author's decoder on this buffer itself, never on what it wraps.
 * The one-argument form is strict: `readText(length, Utf8.Strict)`.
 */
expect fun <D> ReadBuffer.readText(
    length: Int,
    policy: TextPolicy<*, D>,
): D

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
 * The one-argument form is strict: `writeText(text, Utf8.Strict)`.
 */
fun <W> WriteBuffer.writeText(
    text: CharSequence,
    policy: TextPolicy<W, *>,
): W = dispatchWriteText(text, policy, { t -> writeUtf8SubstitutingPlatform(t) }, { t -> writeUtf8StrictPlatform(t) })

/** Writes [text] as UTF-8, substituting U+FFFD for an unpaired surrogate; returns the bytes written. */
internal expect fun WriteBuffer.writeUtf8SubstitutingPlatform(text: CharSequence): Int

/**
 * Writes [text] as UTF-8 in one pass, rejecting an unpaired surrogate: returns the bytes written, or `~index` of the first
 * unpaired surrogate with the position and limit as they were. Bytes past the position may have been stored; none is visible.
 */
internal expect fun WriteBuffer.writeUtf8StrictPlatform(text: CharSequence): Int

/**
 * The strict write for a body that only substitutes: write, then look for an unpaired surrogate only when the text was not all
 * ASCII (an ASCII text writes exactly one byte a char and nothing else does), and put the position back when there is one.
 * A write that overflows reports an unpaired surrogate first, as the checked-first order always did.
 */
internal inline fun WriteBuffer.strictAfterSubstituting(
    text: CharSequence,
    write: (CharSequence) -> Int,
): Int {
    val start = position()
    val written =
        try {
            write(text)
        } catch (
            @Suppress("SwallowedException") overflow: BufferOverflowException,
        ) {
            val bad = Utf8TextEncoder.firstMalformedIndex(text)
            if (bad >= 0) return bad.inv()
            throw overflow
        }
    if (written == text.length) return written
    val bad = Utf8TextEncoder.firstMalformedIndex(text)
    if (bad < 0) return written
    position(start)
    return bad.inv()
}

/** The strict write for a writer no platform body claims: checked first, so nothing is written, then the substituting fallback. */
internal fun WriteBuffer.writeUtf8StrictFallback(text: CharSequence): Int {
    val bad = Utf8TextEncoder.firstMalformedIndex(text)
    return if (bad >= 0) bad.inv() else writeUtf8SubstitutingFallback(text)
}

/** What a wrapper (a pooled buffer or slice) wraps, or this buffer itself; the wrapper checks it is still live. */
@OptIn(InternalBufferApi::class)
internal fun ReadBuffer.textTarget(): ReadBuffer = if (this is BufferWrapper) wrapped().unwrapFully() else this

/** Same as [textTarget] for [writeText]. */
@OptIn(InternalBufferApi::class)
internal fun WriteBuffer.textWriteTarget(text: CharSequence): WriteBuffer =
    when (this) {
        is BufferWrapper -> wrapped().unwrapFully() as WriteBuffer
        is PlatformBuffer -> this
        is TextForwarding -> textDestination(text)
        else -> this
    }

// Generic bodies for a ReadBuffer/WriteBuffer no platform text body claims (a user implementation).

internal fun <D> ReadBuffer.readTextCommon(
    length: Int,
    policy: TextPolicy<*, D>,
): D = dispatchReadText(this, length, policy)

/**
 * Substituting UTF-8 for any writer: encoded a byte at a time through its own [WriteBuffer.writeByte], so a wrapper that
 * implements none of the text machinery still allocates nothing. A writer that keeps its bytes in one buffer can do better
 * through [TextForwarding].
 */
internal fun WriteBuffer.writeUtf8SubstitutingCommon(text: CharSequence): Int = Utf8TextEncoder.writeSubstituting(this, text)

/**
 * A writer or wrapper kind the text extensions reach only through [TextSinks]: its code is linked into a program
 * only when that program builds one, because only its own constructor names it.
 */
@InternalBufferApi
interface ChainTextSink {
    /** Writes [text] as lenient UTF-8 and returns the bytes, or -1 when [writer] is not this sink's kind of writer. */
    fun writeSubstituting(
        writer: WriteBuffer,
        text: CharSequence,
    ): Int

    /** Whether [writer] is this sink's kind of writer and has no remaining space to fill. */
    fun refusesFill(writer: WriteBuffer): Boolean = false
}

/** Each slot is set by the constructor of the kind it serves and is null until a program builds one. */
@InternalBufferApi
object TextSinks {
    var chain: ChainTextSink? = null
    internal var counting: ChainTextSink? = null
}

/** The bytes a counter or a chain wrote for [text], or -1 when this writer is neither. */
@OptIn(InternalBufferApi::class)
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
