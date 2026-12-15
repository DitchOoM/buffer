package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.stream.StreamProcessor

/** Writes [T] to a [WriteBuffer]. */
interface Encoder<in T> {
    fun encode(
        buffer: WriteBuffer,
        value: T,
        context: EncodeContext,
    )

    /**
     * The size of THIS value on the wire. For a [Codec] it narrows the codec's `wireSize` range; this encoder
     * alone defaults to [WireSize.atLeast] zero bytes: nothing known.
     */
    fun wireSize(
        value: T,
        context: EncodeContext,
    ): WireSize = WireSize.atLeast(ByteCount.ZERO)

    /**
     * Starting-capacity hint consulted by `encodeToPlatformBuffer` when
     * [wireSize] is not exact. A cheap lower-bound guess —
     * NOT a contract: under-hinting costs grow-and-retry doublings (the
     * pre-hint behavior), over-hinting costs one-time allocation slack;
     * neither affects the encoded bytes.
     *
     * Generated codecs override this with `O(field count)` arithmetic —
     * fixed widths as constants plus `String.length` per string field
     * (exact for ASCII content, a ≥⅓ lower bound for any UTF-8) plus
     * nested/element hints. Hand-written encoders may override it whenever
     * they can guess better than [DEFAULT_SIZE_HINT].
     */
    fun sizeHint(
        value: T,
        context: EncodeContext,
    ): Int = DEFAULT_SIZE_HINT

    companion object {
        /** Fallback starting capacity when an encoder offers no better guess. */
        public const val DEFAULT_SIZE_HINT: Int = 64
    }
}

/**
 * Reads [T] synchronously from a pre-bounded [ReadBuffer].
 *
 * Codecs must not retain the buffer/slice past return. The framework releases
 * the slice on normal exit or exception via lexical `slice().use { }` /
 * `withBuffer { }` semantics. To produce a value that outlives the decode
 * scope, the codec copies bytes out at the boundary:
 *
 * - [ReadBuffer.copyToByteArray] — fresh heap `ByteArray`, safe to retain.
 * - `factory.allocate(remaining).also { it.write(buffer); it.resetForRead() }`
 *   — consumer-owned `PlatformBuffer`.
 * - `buffer.toNativeData()` → platform decoder → typed value (e.g. `Bitmap`
 *   wrapping `PlatformBitmap`) — zero-copy into a typed handle.
 *
 * See `buffer-codec/CLAUDE.md` "Canonical decode patterns" for worked
 * examples of each.
 */
interface Decoder<out T> {
    fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): T
}

/**
 * Reads [T] asynchronously from a pre-bounded [ReadBuffer] slice.
 *
 * Codecs must not retain the buffer/slice past return. The framework releases
 * the slice on normal exit, exception, or cancellation via lexical
 * `slice().use { }` / `withBuffer { }` semantics. The same consumer-boundary
 * copy primitives apply as on [Decoder.decode] — see that interface's kdoc.
 */
interface SuspendingDecoder<out T> {
    suspend fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): T
}

/**
 * A codec whose wire format frames a stream: it can size the next frame without consuming
 * bytes. Streaming loops gate calls to the synchronous [Decoder] on it.
 *
 * Not every [Codec] is one: a format with no determinable frame size does not implement
 * it, so "it compiles" means "it frames".
 */
interface FrameDetector {
    /**
     * The size of the frame starting [baseOffset] bytes into [stream], read without
     * consuming or allocating. Declare it as soon as the codec knows it, before the
     * frame has arrived, so a streaming loop can reject or skip an oversized frame
     * early.
     */
    fun frameSize(
        stream: StreamProcessor,
        baseOffset: Int = 0,
    ): FrameSize
}

/**
 * Convenience union of [Encoder] and [Decoder], with what it knows about its encoded size.
 *
 * Send-only consumers can implement just [Encoder]; receive-only consumers
 * just [Decoder] or [SuspendingDecoder]. A codec that also frames a stream
 * implements [FrameDetector] too. Generated code emits whichever subset the
 * consumer's per-field path-reachability requires.
 *
 * ## Size
 *
 * The [wireSize] property is the range of the *type*: every value encodes inside it. It is abstract, so a codec
 * always says what it knows (a codec that knows nothing says `WireSize.atLeast(0.bytes)`). `wireSize(value, context)`
 * narrows it to one value and must be O(1): it may read a length or a flag, never scan text or
 * compress. The range drives both directions: an encoder sizes its first link and runs the
 * [encodeIfFits] check from it, and a decoder waits for [WireSize.min] bytes before trying and
 * rejects a declared length past the maximum before buffering anything ([readFrameWithinRange]).
 *
 * ## Where encoding runs
 *
 * Encoding is the caller's work, never the connection's: the connection's loop only takes finished
 * links and sends them. A small [WireSize.exact] or bounded value is encoded in place, where a thread
 * hop costs more than the encode; an open-ended value, or one larger than a link, is encoded on a
 * worker. [shouldEncodeOffThread] makes that call from the range. No dispatcher lives in this module.
 */
interface Codec<T> :
    Encoder<T>,
    Decoder<T> {
    /** The range ANY value of this type fits, known without a value. */
    val wireSize: WireSize

    /**
     * The size of THIS value, inside the type's [wireSize] range and narrower when the value says more (an
     * absent optional field is exact 0). O(1): reads lengths and flags, never scans text or compresses. Defaults to the [wireSize] property.
     * This is the only per-value size: override it here, there is no one-argument form.
     */
    override fun wireSize(
        value: T,
        context: EncodeContext,
    ): WireSize = wireSize
}

/**
 * Marker interface for self-contained typed payload slot types.
 *
 * Generic-bounded payload slots (`<P : Payload>`) accept any type that
 * implements this interface plus `Nothing` (covariance).
 *
 * **Strict transitive shape rule** (buffer-codec lockdown v1, Change 1): the
 * KSP processor walks the declared shape of every concrete `Payload`-
 * implementing type referenced from an `@ProtocolMessage` data class and
 * rejects raw-bytes types anywhere in that shape — `ReadBuffer`,
 * `WriteBuffer`, `PlatformBuffer`, `ByteArray`, primitive arrays,
 * `java.nio.ByteBuffer`. The walk descends through value-class wrappers and
 * sealed `Payload` trees.
 *
 * Why: a `Payload` outlives the codec's decode scope, but a raw-bytes
 * member can reference reclaimed pool memory (the JS-aliased `ByteArray`
 * case) or carry implicit ownership obligations the type system can't
 * verify. Self-contained typed values close the bug class at compile time.
 *
 * Decode into a self-contained typed value:
 * - a value class around a scalar / `String` / domain object
 * - a platform-native handle (e.g. `Bitmap` over `PlatformBitmap` via
 *   `buffer.toNativeData()` → platform decoder)
 *
 * For consumers who genuinely need raw bytes (IPC forwarding, persistence,
 * debug capture), step outside the `Payload` abstraction: a non-`Payload`
 * result type decoded by a hand-written `Codec<YourType>`. Inside that
 * codec, use `ReadBuffer.copyToByteArray` for heap bytes, or
 * `factory.allocate().write(source)` for a consumer-owned `PlatformBuffer`.
 */
interface Payload

/**
 * Open base class for decode failures. Protocol layers subclass and attach
 * domain-specific fields (e.g., `MqttReasonCode`, `WebSocketCloseCode`).
 */
open class DecodeException(
    val fieldPath: String,
    val bufferPosition: Int,
    val expected: String,
    val actual: String,
    cause: Throwable? = null,
) : IllegalStateException(
        "Decode failed at $fieldPath (offset=$bufferPosition): expected $expected, got $actual",
        cause,
    )

/**
 * Open base class for encode failures. Protocol layers subclass and attach
 * domain-specific fields.
 */
open class EncodeException(
    val fieldPath: String,
    val reason: String,
    cause: Throwable? = null,
) : IllegalStateException("Encode failed at $fieldPath: $reason", cause)
