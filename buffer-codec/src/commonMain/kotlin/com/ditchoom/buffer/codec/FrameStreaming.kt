package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.jvm.JvmInline

private const val MAX_ENCODE_CAPACITY = 1 shl 30 // 1 GiB safety ceiling

/**
 * Encodes [value] with this [Encoder] into a fresh [PlatformBuffer] allocated by [factory],
 * positioned for reading (`position = 0`, `limit = encoded size`).
 *
 * When the encoder reports a [WireSize.Exact] size the buffer is allocated exactly once. For
 * [WireSize.BackPatch] encoders the capacity starts from an estimate and doubles on
 * [BufferOverflowException] until the value fits (capped at 1 GiB). A seek past the limit is a
 * [BufferOverflowException] on every platform, so it grows too; any other exception, including a
 * negative seek's or an encoder's own [IllegalArgumentException], escapes on the first attempt.
 *
 * Frees the allocated buffer on any exception from [Encoder.encode] — not just the overflow-retry
 * path — so a failing encode never leaks native memory.
 *
 * This is the canonical home for codec→buffer encoding; the transport bridges (buffer-ktor,
 * buffer-flow) build their frame helpers on top of it so the overflow-retry policy lives in one
 * place.
 *
 * @param value the value to encode.
 * @param factory allocator for the destination buffer (default [BufferFactory.Default]).
 * @param context encode context threaded to the encoder (default [EncodeContext.Empty]).
 */
public fun <T> Encoder<T>.encodeToPlatformBuffer(
    value: T,
    factory: BufferFactory = BufferFactory.Default,
    context: EncodeContext = EncodeContext.Empty,
): PlatformBuffer {
    var capacity =
        when (val size = wireSize(value, context)) {
            is WireSize.Exact -> maxOf(size.bytes, 1)
            // The encoder's lower-bound guess (generated codecs sum fixed
            // widths + String.length per string field); clamped ≥ 1 so a
            // zero hint still allocates. Under-hints grow-and-retry.
            WireSize.BackPatch -> maxOf(sizeHint(value, context), 1)
        }
    while (true) {
        val buffer = factory.allocate(capacity)
        var freeOnExit = true
        try {
            encode(buffer, value, context)
            buffer.resetForRead()
            freeOnExit = false
            return buffer
        } catch (overflow: BufferOverflowException) {
            freeOnExit = false
            buffer.freeNativeMemory()
            capacity = grownCapacityOrRethrow(capacity, overflow)
        } finally {
            if (freeOnExit) buffer.freeNativeMemory()
        }
    }
}

/** Double [capacity] toward [MAX_ENCODE_CAPACITY]; rethrow [cause] once the ceiling is reached. */
private fun grownCapacityOrRethrow(
    capacity: Int,
    cause: BufferOverflowException,
): Int {
    if (capacity >= MAX_ENCODE_CAPACITY) throw cause
    return minOf(capacity * 2, MAX_ENCODE_CAPACITY)
}

/** What [readFrame] found in a stream: a whole frame's decoded value, or not enough bytes yet. */
public sealed interface Frame<out T> {
    /** A whole frame was decoded (and consumed); [value] is the decoder's answer, which may itself be null. */
    @JvmInline
    public value class Value<out T>(
        public val value: T,
    ) : Frame<T>

    /** The stream does not hold a whole frame yet. Nothing was consumed: append more bytes and retry. */
    public data object NeedsMoreData : Frame<Nothing>
}

/**
 * Reads the next complete frame from [stream] as an owned value. See the scoped overload for the rules;
 * this is that overload with a block that keeps the value, so use it only with a decoder whose values do
 * not point into the frame's bytes.
 */
public fun <T> Codec<T>.readFrame(
    stream: StreamProcessor,
    context: DecodeContext = DecodeContext.Empty,
): Frame<T> = readFrame(stream, context) { it }

/**
 * Decodes the next complete frame in [stream] and runs [block] on the value while the frame's bytes are
 * still held, so a decoder that returns views into them is safe here. Answers [Frame.Value] with what
 * [block] returned, or [Frame.NeedsMoreData] with nothing consumed: append more transport bytes and retry.
 *
 * The frame is sized by this codec's [FrameDetector.peekFrameSize] without consuming bytes, checked
 * against [MaxFrameBytesKey] (default [DEFAULT_MAX_FRAME_BYTES]) before anything is sliced, and then
 * decoded from exactly that many bytes, which return to the pool when [block] returns. The ceiling is
 * what bounds a streaming loop: a peer declaring a frame it never sends would otherwise be buffered
 * without end. A non-positive size is rejected for the same reason (a peek whose arithmetic overflowed).
 *
 * @throws IllegalStateException if this codec does not participate in frame detection
 *   ([PeekResult.NoFraming]): a wire format with no determinable frame size cannot drive a streaming
 *   loop. Frame it explicitly (a length prefix, for one).
 * @throws FrameTooLargeException if the declared frame size exceeds the ceiling in effect or is not a
 *   positive byte count.
 */
public fun <T, R> Codec<T>.readFrame(
    stream: StreamProcessor,
    context: DecodeContext = DecodeContext.Empty,
    block: (T) -> R,
): Frame<R> =
    when (val peek = peekFrameSize(stream)) {
        is PeekResult.Complete -> {
            val maxFrameBytes = context[MaxFrameBytesKey] ?: DEFAULT_MAX_FRAME_BYTES
            if (peek.bytes !in 1..maxFrameBytes) {
                throw FrameTooLargeException(declaredBytes = peek.bytes, maxBytes = maxFrameBytes)
            }
            if (stream.available() < peek.bytes) {
                Frame.NeedsMoreData
            } else {
                Frame.Value(stream.readBufferScoped(peek.bytes) { block(decode(this, context)) })
            }
        }
        PeekResult.NeedsMoreData -> Frame.NeedsMoreData
        PeekResult.NoFraming ->
            throw IllegalStateException(
                "Codec ${this::class.simpleName} does not support frame detection " +
                    "(peekFrameSize returned NoFraming); its wire format has no determinable frame " +
                    "size. Streaming requires a self-delimiting format (e.g. a length prefix).",
            )
    }
