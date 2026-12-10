@file:OptIn(ExperimentalSerializationApi::class)

package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.BufferUnderflowException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.kotlinxio.asRawSink
import com.ditchoom.buffer.kotlinxio.asRawSource
import kotlinx.io.buffered
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.io.decodeFromSource
import kotlinx.serialization.json.io.encodeToSink
import kotlinx.serialization.serializer

/**
 * A [Codec] that writes [T] as UTF-8 JSON with [json] and reads it back, through kotlinx-serialization.
 *
 * ## Copies
 *
 * Neither direction builds the whole document as a `String` or `ByteArray`.
 * - **Encode** streams through a kotlinx-io `Sink` over the destination buffer: the serializer
 *   UTF-8-encodes into pooled kotlinx-io segments and each full segment is copied once into the
 *   [WriteBuffer]. One encode pass plus one segment-to-buffer copy; memory held at any moment is
 *   a few segments, not the document.
 * - **Decode** streams through a kotlinx-io `Source` over the [ReadBuffer]: bytes are copied once
 *   into pooled segments and decoded to characters as the parser asks for them. The document is
 *   never held contiguously on the heap, so the only allocation that grows with the payload is
 *   the decoded value itself.
 *
 * This is not zero-copy: the bytes cross a segment on the way in and on the way out. Measured on
 * the JVM (`KotlinxCodecAllocationTest`): encoding allocates about 390 B per call for a 56 B or a
 * 65 KB document alike, where `encodeToString` allocates the whole document again; decoding
 * allocates the decoded value plus about 140 B of bridge, where `readString` plus
 * `decodeFromString` adds a document-sized `String` (a few dozen bytes cheaper on a tiny document).
 *
 * ## Contract
 *
 * - [decode] consumes the whole of the [ReadBuffer] it is given: the framework bounds the buffer
 *   to one document, and the parser reads to the end of it so trailing non-whitespace is a failure.
 *   The document must be fully buffered before [decode] is called; the [Decoder][com.ditchoom.buffer.codec.Decoder]
 *   contract is synchronous, so a body arriving in pieces is assembled by the caller first.
 * - [encode] may be retried by the caller on [com.ditchoom.buffer.BufferOverflowException] with a
 *   larger buffer, which restarts serialization from the value; pass a [sizeHint] near the
 *   typical document size to avoid retries.
 * - A malformed document, a value the format cannot represent or a serializer's own rejection is
 *   reported as [KotlinxDecodeException] / [KotlinxEncodeException], never as the library's
 *   exception.
 *
 * Built on `kotlinx-serialization-json-io`'s `encodeToSink` / `decodeFromSource`, which
 * kotlinx-serialization marks `@ExperimentalSerializationApi`.
 *
 * @param json the configured format: unknown keys, defaults, lenience and naming follow it.
 * @param serializer the serializer for [T].
 * @param sizeHint starting capacity [com.ditchoom.buffer.codec.encodeToPlatformBuffer] tries
 *   before it grows the buffer.
 */
public class KotlinxCodec<T>(
    private val json: Json,
    private val serializer: KSerializer<T>,
    private val sizeHint: Int = Encoder.DEFAULT_SIZE_HINT,
) : Codec<T> {
    init {
        require(sizeHint > 0) { "sizeHint must be positive: $sizeHint" }
    }

    override fun encode(
        buffer: WriteBuffer,
        value: T,
        context: EncodeContext,
    ) {
        val sink = buffer.asRawSink().buffered()
        try {
            json.encodeToSink(serializer, value, sink)
        } catch (failure: SerializationException) {
            throw failure.bufferFailure() ?: KotlinxEncodeException(serializer.descriptor.serialName, failure)
        }
        sink.flush()
    }

    override fun sizeHint(
        value: T,
        context: EncodeContext,
    ): Int = sizeHint

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): T {
        val start = buffer.position()
        try {
            return json.decodeFromSource(serializer, buffer.asRawSource().buffered())
        } catch (failure: IllegalArgumentException) {
            // SerializationException extends IllegalArgumentException; so does a `require` in the
            // value's constructor rejecting what the document said.
            throw failure.bufferFailure() ?: KotlinxDecodeException(serializer.descriptor.serialName, start, failure)
        }
    }
}

/** A [KotlinxCodec] for [T], using [T]'s serializer from this [Json]'s `serializersModule`. */
public inline fun <reified T> Json.codec(sizeHint: Int = Encoder.DEFAULT_SIZE_HINT): KotlinxCodec<T> =
    KotlinxCodec(this, serializersModule.serializer<T>(), sizeHint)

/**
 * The buffer's own failure underneath a serializer's report, or null when there is none.
 *
 * kotlinx-serialization wraps whatever its sink throws in a [SerializationException]; a full
 * destination is the caller's to handle (`encodeToPlatformBuffer` grows and retries on it), so it
 * must surface as itself rather than as a failed document.
 */
private fun Throwable.bufferFailure(): Throwable? {
    var link: Throwable? = this
    while (link != null) {
        if (link is BufferOverflowException || link is BufferUnderflowException) return link
        link = link.cause
    }
    return null
}
