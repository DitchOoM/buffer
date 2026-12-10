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
 * - **Encode** streams through a kotlinx-io `Sink` over the [WriteBuffer]: the serializer
 *   UTF-8-encodes into pooled segments and each full segment is copied once into the buffer. Every
 *   string, map key and character the serializer writes passes the policy first, on its way into
 *   kotlinx-serialization's encoder, since kotlinx-io's own UTF-8 encoder would turn an unpaired
 *   surrogate into `?`; valid text is scanned with the buffer library's UTF-16 scan and not copied.
 *   Names a serializer's descriptor supplies (properties, serial names, enum constants) are not
 *   checked. A value that may hold a polymorphic, sealed or contextual value takes another route,
 *   because kotlinx-serialization picks the subtype's serializer, and with it the encoder, itself:
 *   a write-nothing walk of the value checks every string first (Strict fails there, nothing
 *   written), then the document streams with the serializer as given. Its strings are therefore
 *   scanned twice, once by the check and once by kotlinx's own transcoding. Under [Utf8.Lenient]
 *   a string that fails the check sends that one document through a `String`, substituted by
 *   [WriteBuffer.writeText]; well-formed input never does.
 * - **Decode** streams through a kotlinx-io `Source` over the [ReadBuffer]: bytes are copied once
 *   into pooled segments, each segment is validated by the buffer library's UTF-8 decoder while it
 *   is still in cache (a segment of well-formed bytes is used as it is; an ill-formed one is
 *   rewritten under [Utf8.Lenient]), and the parser decodes characters from them as it asks. The
 *   document is never held contiguously on the heap; only the decoded value grows with the payload.
 *
 * Measured on the JVM (`KotlinxCodecAllocationTest`), heap bytes per call: encoding allocates about
 * 530 B for a 56 B document and for a 65 KB one alike, where `encodeToString` plus `writeString`
 * allocates the whole document again (about 65 KB); through `encodeToPlatformBuffer` they are about
 * 860 B and 890 B, the pooled links and the exact copy being native memory. Decoding allocates the
 * decoded value plus about 150 B of bridge for a small document, and for a 65 KB one about 65 KB
 * less than `readString` plus `decodeFromString`.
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
    // How an encode builds its document, decided from the serializer's descriptor. A polymorphic value
    // hidden behind a serializer that claims a primitive is found only when an encode reaches it; the
    // answer is the same for every later encode, so it is remembered.
    @kotlin.concurrent.Volatile
    private var route: EncodeRoute =
        when (text) {
            Utf8.Strict -> routeFor(Surrogates.Reject)
            Utf8.Lenient -> routeFor(Surrogates.Substitute)
            else -> EncodeRoute.Document
        }

    private fun routeFor(surrogates: Surrogates): EncodeRoute =
        if (serializer.descriptor.mayHoldPolymorphicValue()) EncodeRoute.Scan(surrogates) else EncodeRoute.Stream(surrogates)

    override fun encode(
        buffer: WriteBuffer,
        value: T,
        context: EncodeContext,
    ) {
        val start = buffer.position()
        try {
            when (val current = route) {
                is EncodeRoute.Stream -> encodeStreaming(buffer, value, current.surrogates, start)
                is EncodeRoute.Scan -> encodeScanned(buffer, value, current.surrogates)
                EncodeRoute.Document -> encodeViaString(buffer, value)
            }
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            // Atomic: whatever was written before the failure is abandoned past the position.
            buffer.position(start)
            throw encodeFailure(failure)
        }
    }

    private fun encodeStreaming(
        buffer: WriteBuffer,
        value: T,
        surrogates: Surrogates,
        start: Int,
    ) {
        try {
            stream(buffer, value, surrogates)
        } catch (failure: Exception) {
            // kotlinx-serialization may wrap what a serializer's encoder throws.
            if (failure.causeChain().none { it is PolymorphicValueException }) throw failure
            route = EncodeRoute.Scan(surrogates)
            buffer.position(start)
            encodeScanned(buffer, value, surrogates)
        }
    }

    // Every string is checked first by a write-nothing walk of the value, then the document is
    // streamed with the serializer as given: no string in it can reach kotlinx-io's encoder ill-formed.
    // Under Lenient a string that fails the check is substituted by building the document as a String.
    private fun encodeScanned(
        buffer: WriteBuffer,
        value: T,
        surrogates: Surrogates,
    ) {
        try {
            serializer.serialize(SurrogateScan(json), value)
        } catch (failure: Exception) {
            if (surrogates === Surrogates.Reject || failure.malformedText() == null) throw failure
            encodeViaString(buffer, value)
            return
        }
        val sink = buffer.asRawSink().buffered()
        json.encodeToSink(serializer, value, sink)
        sink.flush()
    }

    // Through kotlinx-io's streaming sink; every string is checked on its way into the serializer,
    // before the sink's own UTF-8 encoder could turn an unpaired surrogate into `?`.
    private fun stream(
        buffer: WriteBuffer,
        value: T,
        surrogates: Surrogates,
    ) {
        val sink = buffer.asRawSink().buffered()
        json.encodeToSink(serializer.checkedBy(surrogates), value, sink)
        sink.flush()
    }

    // A custom policy's transcoder is not a per-string rule, so its document is built as a String
    // and written under it.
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

private sealed interface EncodeRoute {
    /** Through kotlinx-io's streaming sink, every string checked by [surrogates] on its way in. */
    class Stream(
        val surrogates: Surrogates,
    ) : EncodeRoute

    /**
     * A write-nothing walk of the value checks every string by [surrogates] first, then the document
     * streams with the serializer as given: for values that may hold a polymorphic value.
     */
    class Scan(
        val surrogates: Surrogates,
    ) : EncodeRoute

    /** As one `String`, then written under the text policy. */
    data object Document : EncodeRoute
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
