package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.stream.StreamProcessor

private const val MAX_ENCODE_CAPACITY = 1 shl 30 // 1 GiB safety ceiling

/**
 * Encodes [value] with this [Encoder] into a fresh [PlatformBuffer] allocated by [factory],
 * positioned for reading (`position = 0`, `limit = encoded size`), always of exactly the encoded size.
 *
 * - An encoder reporting an exact [WireSize.exact] size gets one allocation of that size and one
 *   encode; one that then writes past it misdeclared, and the capacity doubles and it encodes again.
 * - An encoder whose size is a range, not exact, is encoded once into pooled links ([encodeToSegments]), then those
 *   are copied once into a buffer of the exact size: one encode, one copy, no guessed capacity and
 *   no re-encode. A value over 1 GiB is a [BufferOverflowException].
 *
 * Frees the allocated buffer, and returns any pooled links, on any exception from [Encoder.encode].
 *
 * This is the canonical home for codec to buffer encoding; the transport bridges (buffer-ktor
 * and the like) build their frame helpers on top of it.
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
    val size = wireSize(value, context)
    return if (size.isExact) {
        encodeExactToPlatformBuffer(value, size.min.inWholeBytes.toInt(), factory, context)
    } else {
        encodeUnknownSizeToPlatformBuffer(value, factory, context)
    }
}

// One allocation of the declared size. An encoder that wrote past it misdeclared its size: the
// capacity doubles and the value is encoded again (capped at 1 GiB).
private fun <T> Encoder<T>.encodeExactToPlatformBuffer(
    value: T,
    declaredSize: Int,
    factory: BufferFactory,
    context: EncodeContext,
): PlatformBuffer {
    var capacity = maxOf(declaredSize, 1)
    while (true) {
        val buffer = factory.allocate(capacity.bytes)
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

/**
 * Reads the next complete frame from [stream], or returns `null` when the stream does not yet hold
 * a whole frame. A `null` return is the streaming loop's signal to pull more transport bytes,
 * [StreamProcessor.append] them, and retry.
 *
 * Sizes the frame with [FrameDetector.frameSize] without consuming bytes, then decodes exactly
 * that many via [StreamProcessor.readBufferScoped], so the sliced frame is released back to the
 * pool after [Decoder.decode] returns.
 *
 * A declared size is checked against [MaxFrameBytesKey] (defaulting to [DEFAULT_MAX_FRAME_BYTES])
 * as soon as the codec reports it, before the frame has arrived and before anything is sliced: a
 * peer that declares a frame far larger than it sends cannot make the caller buffer toward it.
 *
 * @throws UnframedCodecException if this codec reports [FrameSize.Unframed]: its wire format has
 *   no determinable frame size, so frame it explicitly (e.g. a length prefix).
 * @throws FrameTooLargeException if the declared frame size exceeds the ceiling in effect or is
 *   not a positive byte count.
 */
public fun <T, C> C.readFrame(
    stream: StreamProcessor,
    context: DecodeContext = DecodeContext.Empty,
): T? where C : Decoder<T>, C : FrameDetector =
    frameSize(stream).foldTotal(
        declared = { bytes ->
            val maxFrameBytes = context[MaxFrameBytesKey] ?: DEFAULT_MAX_FRAME_BYTES
            if (bytes < 1L || bytes > maxFrameBytes.inWholeBytes) {
                throw FrameTooLargeException(declaredBytes = bytes, maxBytes = maxFrameBytes)
            }
            val size = bytes.toInt()
            if (stream.available() < size) null else stream.readBufferScoped(size) { decode(this, context) }
        },
        needsMoreData = { null },
        unframed = { throw UnframedCodecException(this) },
    )

/**
 * [detector] reports [FrameSize.Unframed], so a stream of its frames cannot be split.
 */
public class UnframedCodecException(
    public val detector: FrameDetector,
) : IllegalStateException(
        "${detector::class.simpleName} reports FrameSize.Unframed; " +
            "streaming needs a self-delimiting format such as a length prefix",
    )
