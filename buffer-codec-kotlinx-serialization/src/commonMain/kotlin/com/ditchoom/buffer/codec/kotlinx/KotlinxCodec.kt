@file:OptIn(ExperimentalSerializationApi::class)

package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.BufferUnderflowException
import com.ditchoom.buffer.FluentTextPolicy
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.writeText
import kotlinx.io.buffered
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.io.decodeFromSource
import kotlinx.serialization.serializer

/**
 * A [Codec] that writes [T] as UTF-8 JSON with [json] and reads it back, through kotlinx-serialization,
 * with every byte of text judged by [text].
 *
 * ## Text
 *
 * [text] is the buffer library's own policy for both directions, the family codec-generated code
 * accepts, so a document means the same on every platform:
 * - [Utf8.Strict] (the default, as in generated codecs): ill-formed UTF-8 in a document fails the
 *   decode, and an unpaired surrogate in a string fails the encode, each as a typed
 *   [KotlinxDecodeException] / [KotlinxEncodeException] whose cause is the
 *   [MalformedTextException].
 * - [Utf8.Lenient]: ill-formed bytes decode as U+FFFD per the WHATWG maximal-subpart rule and an
 *   unpaired surrogate encodes as U+FFFD, identically on every platform.
 *
 * ## Copies
 *
 * Nothing here is zero-copy.
 * - **Encode** builds the document as one `String` with [json], then writes it with
 *   [WriteBuffer.writeText] under [text]: one document-sized `String` plus one UTF-8 encode into
 *   the buffer. kotlinx-io's streaming sink would avoid the `String`, but it encodes UTF-8 itself
 *   and turns an unpaired surrogate into `?`, which no [FluentTextPolicy] allows.
 * - **Decode** streams through a kotlinx-io `Source` over the [ReadBuffer]: bytes are copied once
 *   into pooled segments, each segment is validated by the buffer library's UTF-8 decoder while it
 *   is still in cache (a segment of well-formed bytes is used as it is; an ill-formed one is
 *   rewritten under [Utf8.Lenient]), and the parser decodes characters from them as it asks. The
 *   document is never held contiguously on the heap; only the decoded value grows with the payload.
 *
 * Measured on the JVM (`KotlinxCodecAllocationTest`), heap bytes per call: encoding a 56 B document
 * allocates about 430 B and a 65 KB one about 65 KB, the same as `encodeToString` plus `writeString`;
 * through `encodeToPlatformBuffer` they are about 790 B and 65.6 KB, the pooled links and the exact
 * copy being native memory. Decoding allocates the decoded value plus about 150 B of bridge for a
 * small document, and for a 65 KB one about 65 KB less than `readString` plus `decodeFromString`.
 *
 * ## Contract
 *
 * - [decode] consumes the whole of the [ReadBuffer] it is given: the framework bounds the buffer
 *   to one document, and the parser reads to the end of it so trailing non-whitespace is a failure.
 *   The document must be fully buffered before [decode] is called; the [Decoder][com.ditchoom.buffer.codec.Decoder]
 *   contract is synchronous, so a body arriving in pieces is assembled by the caller first.
 * - The size is [com.ditchoom.buffer.codec.WireSize.Unknown]: [com.ditchoom.buffer.codec.encodeToPlatformBuffer]
 *   encodes once into pooled links and copies once into a buffer of exactly the document's size;
 *   [com.ditchoom.buffer.codec.encodeToChain] hands the links over without that copy.
 * - A malformed document, a value the format cannot represent or a serializer's own rejection is
 *   reported as [KotlinxDecodeException] / [KotlinxEncodeException], never as the library's
 *   exception.
 *
 * Built on `kotlinx-serialization-json-io`'s `decodeFromSource`, which kotlinx-serialization marks
 * `@ExperimentalSerializationApi`.
 *
 * @param json the configured format: unknown keys, defaults, lenience and naming follow it.
 * @param serializer the serializer for [T].
 * @param text the UTF-8 policy for the document's bytes, both ways.
 */
public class KotlinxCodec<T>(
    private val json: Json,
    private val serializer: KSerializer<T>,
    private val text: FluentTextPolicy = Utf8.Strict,
) : Codec<T> {
    override fun encode(
        buffer: WriteBuffer,
        value: T,
        context: EncodeContext,
    ) {
        val document =
            try {
                json.encodeToString(serializer, value)
            } catch (failure: SerializationException) {
                throw KotlinxEncodeException(serializer.descriptor.serialName, failure)
            }
        try {
            buffer.writeText(document, text)
        } catch (failure: MalformedTextException) {
            throw KotlinxEncodeException(serializer.descriptor.serialName, failure)
        }
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): T {
        val start = buffer.position()
        try {
            return json.decodeFromSource(serializer, PolicyRawSource(buffer, text).buffered())
        } catch (failure: Exception) {
            // SerializationException extends IllegalArgumentException; so does a `require` in the
            // value's constructor rejecting what the document said.
            val malformed = failure.malformedText()
            when {
                malformed != null -> throw KotlinxDecodeException(serializer.descriptor.serialName, start, malformed)
                failure is IllegalArgumentException -> {
                    throw failure.bufferFailure() ?: KotlinxDecodeException(serializer.descriptor.serialName, start, failure)
                }
                else -> throw failure
            }
        }
    }
}

/** A [KotlinxCodec] for [T], using [T]'s serializer from this [Json]'s `serializersModule`. */
public inline fun <reified T> Json.codec(text: FluentTextPolicy = Utf8.Strict): KotlinxCodec<T> =
    KotlinxCodec(this, serializersModule.serializer<T>(), text)

/** The text policy's rejection underneath a serializer's report, or null when there is none. */
private fun Throwable.malformedText(): MalformedTextException? = causeChain().filterIsInstance<MalformedTextException>().firstOrNull()

/**
 * The buffer's own failure underneath a serializer's report, or null when there is none.
 *
 * kotlinx-serialization wraps whatever its source throws in a [SerializationException]; an
 * exhausted source is the buffer's to report, so it must surface as itself rather than as a
 * failed document.
 */
private fun Throwable.bufferFailure(): Throwable? =
    causeChain().firstOrNull { it is BufferOverflowException || it is BufferUnderflowException }

private fun Throwable.causeChain(): Sequence<Throwable> = generateSequence(this) { it.cause }
