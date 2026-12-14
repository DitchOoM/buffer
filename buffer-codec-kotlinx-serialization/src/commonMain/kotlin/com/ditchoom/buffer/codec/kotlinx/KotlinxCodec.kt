@file:OptIn(ExperimentalSerializationApi::class)

package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.BufferUnderflowException
import com.ditchoom.buffer.FluentTextPolicy
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.kotlinxio.asRawSink
import com.ditchoom.buffer.writeText
import kotlinx.io.buffered
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.io.decodeFromSource
import kotlinx.serialization.json.io.encodeToSink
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
 *   [MalformedTextException]. An encode that fails writes nothing: the buffer's position is where
 *   it was. The failure's `charIndex` is the UTF-16 index within the string being written.
 * - [Utf8.Lenient]: ill-formed bytes decode as U+FFFD per the WHATWG maximal-subpart rule and an
 *   unpaired surrogate encodes as U+FFFD, identically on every platform.
 * - Any other policy: the encode builds the document as one `String` and writes it with
 *   [WriteBuffer.writeText], because a custom transcoder is not a per-string rule.
 *
 * ## Copies
 *
 * Nothing here is zero-copy.
 * - **Encode** checks, then streams. A write-nothing walk of the value first checks every string, map
 *   key, character and `JsonElement` it holds with the buffer library's UTF-16 scan (nothing is
 *   allocated for well-formed text); kotlinx-io's own UTF-8 encoder would turn an unpaired surrogate
 *   into `?`. Then the serializer streams through a kotlinx-io `Sink` over the [WriteBuffer]: the
 *   serializer UTF-8-encodes into pooled segments and each full segment is copied once into the
 *   buffer. Strings are scanned twice, once by the check and once by kotlinx's transcoding. The walk
 *   is not kotlinx-serialization's streaming encoder, so polymorphic, sealed and contextual values
 *   are visited through their generic path. Names a serializer's descriptor supplies (properties,
 *   serial names, enum constants) are not checked. Under [Utf8.Strict] a bad string fails the walk,
 *   with nothing written. Under [Utf8.Lenient] it sends that one document through a `String`,
 *   substituted by [WriteBuffer.writeText]; well-formed input never does.
 * - **Decode** streams through a kotlinx-io `Source` over the [ReadBuffer]: bytes are copied once
 *   into pooled segments, each segment is validated by the buffer library's UTF-8 decoder while it
 *   is still in cache (a segment of well-formed bytes is used as it is; an ill-formed one is
 *   rewritten under [Utf8.Lenient]), and the parser decodes characters from them as it asks. The
 *   document is never held contiguously on the heap; only the decoded value grows with the payload.
 *
 * Measured on the JVM (`KotlinxCodecAllocationTest`), heap bytes per call: encoding allocates about
 * 380 B for a 56 B document and 440 B for a 65 KB one, where `encodeToString` plus `writeString`
 * allocates the whole document again (about 65 KB); through `encodeToPlatformBuffer` they are about
 * 730 B and 790 B, the pooled links and the exact copy being native memory. Decoding allocates the
 * decoded value plus about 150 B of bridge for a small document, and for a 65 KB one about 65 KB
 * less than `readString` plus `decodeFromString`.
 *
 * ## Contract
 *
 * - [decode] consumes the whole of the [ReadBuffer] it is given: the framework bounds the buffer
 *   to one document, and the parser reads to the end of it so trailing non-whitespace is a failure.
 *   The document must be fully buffered before [decode] is called; the [Decoder][com.ditchoom.buffer.codec.Decoder]
 *   contract is synchronous, so a body arriving in pieces is assembled by the caller first.
 * - The size is an open-ended [com.ditchoom.buffer.codec.WireSize]: [com.ditchoom.buffer.codec.encodeToPlatformBuffer]
 *   encodes once into pooled links and copies once into a buffer of exactly the document's size;
 *   [com.ditchoom.buffer.codec.encodeToSegments] hands the runs over without that copy.
 * - A malformed document, a value the format cannot represent or a serializer's own rejection is
 *   reported as [KotlinxDecodeException] / [KotlinxEncodeException], never as the library's
 *   exception.
 *
 * Built on `kotlinx-serialization-json-io`'s `encodeToSink` / `decodeFromSource`, which
 * kotlinx-serialization marks `@ExperimentalSerializationApi`.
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
    override val wireSize: WireSize = WireSize.atLeast(0.bytes) // phase 4

    override fun encode(
        buffer: WriteBuffer,
        value: T,
        context: EncodeContext,
    ) {
        val start = buffer.position()
        try {
            when (text) {
                Utf8.Strict -> {
                    serializer.serialize(SurrogateScan(json), value)
                    stream(buffer, value)
                }
                Utf8.Lenient -> if (isWellFormed(value)) stream(buffer, value) else encodeViaString(buffer, value)
                else -> encodeViaString(buffer, value)
            }
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            // Atomic: whatever was written before the failure is abandoned past the position.
            buffer.position(start)
            throw encodeFailure(failure)
        }
    }

    // A write-nothing walk of the value: every string it holds is checked before any of it is streamed.
    private fun isWellFormed(value: T): Boolean =
        try {
            serializer.serialize(SurrogateScan(json), value)
            true
        } catch (failure: Exception) {
            if (failure.malformedText() == null) throw failure
            false
        }

    // Through kotlinx-io's streaming sink, with the serializer as given: no string in the value can
    // reach kotlinx-io's own UTF-8 encoder ill-formed, which would turn it into `?`.
    private fun stream(
        buffer: WriteBuffer,
        value: T,
    ) {
        val sink = buffer.asRawSink().buffered()
        json.encodeToSink(serializer, value, sink)
        sink.flush()
    }

    // The document as one `String`, written under the text policy: a custom policy's transcoder is not
    // a per-string rule, and Lenient substitutes through it.
    private fun encodeViaString(
        buffer: WriteBuffer,
        value: T,
    ) {
        buffer.writeText(json.encodeToString(serializer, value), text)
    }

    private fun encodeFailure(failure: Throwable): Throwable {
        val malformed = failure.malformedText()
        return when {
            malformed != null -> KotlinxEncodeException(serializer.descriptor.serialName, malformed)
            failure is SerializationException ->
                failure.bufferFailure()
                    ?: KotlinxEncodeException(serializer.descriptor.serialName, failure)
            else -> failure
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
