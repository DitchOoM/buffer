package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.stream.StreamProcessor

/**
 * Reads the next frame from [stream] the way the codec's [Codec.wireSize] says to, or returns `null` while the
 * stream does not yet hold a whole frame (the signal to append more transport bytes and retry).
 *
 * The range drives it:
 * - **min**: nothing is tried until the stream holds [WireSize.min] bytes, so a decoder never retries on a
 *   fragment too small to hold the message.
 * - **max**: the limit on untrusted input. A declared frame past the codec's maximum (or past [MaxFrameBytesKey],
 *   whichever is smaller) is a [FrameTooLargeException] as soon as it is declared, before any of it is buffered
 *   toward; one under the minimum is a [FrameBelowMinimumException].
 *
 * A frame that arrives in several chunks is joined by the stream before the decode, so the codec always reads
 * one contiguous value. Otherwise as [readFrame].
 */
fun <T, C> C.readFrameWithinRange(
    stream: StreamProcessor,
    context: DecodeContext = DecodeContext.Empty,
): T? where C : Codec<T>, C : FrameDetector {
    val range = wireSize
    if (stream.available() < range.min.toIntClamped()) return null
    return frameSize(stream).foldTotal(
        declared = { bytes ->
            val ceiling = minOf(context[MaxFrameBytesKey] ?: DEFAULT_MAX_FRAME_BYTES, range.maxOrUnbounded().toCeiling())
            val floor = maxOf(1L, range.min.inWholeBytes)
            if (bytes > ceiling.inWholeBytes || bytes < 1L) {
                throw FrameTooLargeException(declaredBytes = bytes, maxBytes = ceiling)
            }
            if (bytes < floor) throw FrameBelowMinimumException(bytes.bytes, range.min)
            val size = bytes.toInt()
            if (stream.available() < size) null else stream.readBufferScoped(size) { decode(this, context) }
        },
        needsMoreData = { null },
        unframed = { throw UnframedCodecException(this) },
    )
}

private fun Long.toCeiling(): ByteCount = if (this < 0 || this > Int.MAX_VALUE) Int.MAX_VALUE.bytes else toLong().bytes

/** A frame declared [declaredBytes], under the [min] its codec's range allows. */
class FrameBelowMinimumException(
    val declaredBytes: ByteCount,
    val min: ByteCount,
) : DecodeException(
        fieldPath = "<frame>",
        bufferPosition = 0,
        expected = "a frame of at least $min",
        actual = declaredBytes.inWholeBytes.toString(),
    )
