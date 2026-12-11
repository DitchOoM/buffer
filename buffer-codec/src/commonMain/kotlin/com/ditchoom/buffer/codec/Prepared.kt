package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import kotlin.jvm.JvmInline

/**
 * A message encoded once and kept, so its exact size is known before the first byte goes out and the same
 * bytes can go out more than once (a retry, a fan-out to many peers).
 *
 * [size] is exact. [forEachLink] lends the pooled links for a gather write; [writeTo] copies them once into a
 * buffer. Either may run any number of times until [close], which returns the links to the pool once, however
 * often it is called. The caller owns it throughout: it is the encoder and the consumer both, so there is no hand-off.
 * A copy of the handle is the same message; a stale copy fails. Use after [close] is an [EncodedReleasedException].
 *
 * Needed only when the size must be known first and cannot be backfilled, or the message goes out more than once;
 * otherwise [encodeOwned] and a length prefix backfilled in place cost no more.
 */
@JvmInline
value class Prepared internal constructor(
    private val encoded: Encoded,
) {
    /** The exact encoded size. */
    val size: ByteCount get() = encoded.size

    /** Lends each contiguous run, in order, to [action] for a gather write; a view is valid only during the call. */
    inline fun forEachLink(action: (ReadBuffer) -> Unit) = encoded().forEachLink(action)

    /** Copies the encoded bytes once into [destination] at its position, advancing it by [size]. */
    fun writeTo(destination: WriteBuffer) = encoded.copyTo(destination)

    /** Returns the links to the pool, once. */
    fun close() = encoded.close()

    /** Runs [block] and releases the links after it, whatever it does. */
    inline fun <R> use(block: (Prepared) -> R): R {
        try {
            return block(this)
        } finally {
            close()
        }
    }

    @PublishedApi
    internal fun encoded(): Encoded = encoded
}

/**
 * Encodes [value] once into pooled links and keeps them as a [Prepared]; [budget] and the typed refusal are
 * those of [encodeOwned]. Close the result after its last use.
 */
fun <T> Codec<T>.prepare(
    value: T,
    context: EncodeContext = EncodeContext.Empty,
    budget: ByteCount = DEFAULT_MESSAGE_BUDGET,
): Prepared = Prepared(encodeOwned(value, context, budget))
