package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.FluentTextPolicy
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.Utf8Window
import com.ditchoom.buffer.readText
import kotlinx.io.Buffer
import kotlinx.io.RawSource
import kotlinx.io.UnsafeIoApi
import kotlinx.io.unsafe.UnsafeBufferOperations
import kotlinx.io.writeString

/**
 * A kotlinx-io [RawSource] over [source] whose UTF-8 is exactly what [text] decodes: kotlinx-io's
 * own decoder would replace ill-formed bytes as the platform pleases, so the bytes it sees are
 * already checked here.
 *
 * Each read copies one segment's worth out of [source] into the sink's tail segment, then
 * validates that segment while it is in cache. A trailing sequence cut off by the segment's end
 * is handed back to [source] for the next read, so a code point is never judged in halves.
 * A well-formed segment is passed through untouched. An ill-formed one fails with
 * [MalformedTextException.IllFormedBytes] under [Utf8.Strict] and is rewritten with U+FFFD per
 * the maximal-subpart rule under [Utf8.Lenient]; any other policy decodes through its own
 * `readText`.
 */
@OptIn(InternalBufferApi::class, UnsafeIoApi::class)
internal class PolicyRawSource(
    private val source: ReadBuffer,
    private val text: FluentTextPolicy,
) : RawSource {
    private val windowStart = source.position()
    private var closed = false

    // What a lenient rewrite of the segment just copied decodes to; empty when it was well-formed.
    private var rewritten = ""

    override fun readAtMostTo(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        check(!closed) { "the source has been closed" }
        require(byteCount >= 0L) { "byteCount ($byteCount) < 0" }
        val remaining = source.remaining()
        if (byteCount == 0L) return 0L
        if (remaining == 0) return -1L
        // A request under one code point could not make progress past a cut-off sequence.
        val request =
            minOf(
                remaining.toLong(),
                maxOf(byteCount, MAX_SEQUENCE_BYTES.toLong()),
                UnsafeBufferOperations.maxSafeWriteCapacity.toLong(),
            ).toInt()
        val more = remaining > request
        val consumedBefore = source.position() - windowStart
        return when (text) {
            Utf8.Strict, Utf8.Lenient -> copyChecked(sink, request, more, consumedBefore)
            else -> copyDecoded(sink, request, more)
        }
    }

    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    private fun copyChecked(
        sink: Buffer,
        request: Int,
        more: Boolean,
        consumedBefore: Int,
    ): Long {
        val startPosition = source.position()
        // The byte count the lambda returns is not the count consumed: `copied` below reads the source position.
        val _ =
            UnsafeBufferOperations.writeToTail(sink, request) { bytes, start, _ ->
                source.readInto(bytes, start, request)
                val complete = if (more) completePrefix(bytes, start, request) else request
                source.position(startPosition + complete)
                passThroughOrRewrite(bytes, start, complete, consumedBefore)
            }
        val copied = source.position() - startPosition
        if (rewritten.isNotEmpty()) {
            sink.writeString(rewritten)
            rewritten = ""
        }
        return copied.toLong()
    }

    // The bytes the segment keeps: all of them when well-formed, none when [rewritten] replaces them.
    private fun passThroughOrRewrite(
        bytes: ByteArray,
        start: Int,
        length: Int,
        consumedBefore: Int,
    ): Int {
        val malformedAt = Utf8Window.firstMalformedOffset(bytes, start, length)
        return when {
            malformedAt == Utf8Window.WELL_FORMED -> length
            text === Utf8.Strict -> throw MalformedTextException.IllFormedBytes(consumedBefore + malformedAt)
            else -> {
                rewritten = Utf8Window.decodeSubstituting(bytes, start, length)
                0
            }
        }
    }

    private fun copyDecoded(
        sink: Buffer,
        request: Int,
        more: Boolean,
    ): Long {
        val length = if (more) completePrefixOf(request) else request
        sink.writeString(source.readText(length, text))
        return length.toLong()
    }

    // The same cut-off rule as completePrefix, for bytes still in the source: peek them back.
    private fun completePrefixOf(request: Int): Int {
        val position = source.position()
        var cut = request
        var back = 1
        // per-byte: at most TAIL_WINDOW bytes of a cut UTF-8 character
        while (back <= minOf(MAX_SEQUENCE_BYTES - 1, request)) {
            val byte = source.get(position + request - back).toInt() and BYTE_MASK
            val verdict = classify(byte, back)
            if (verdict == Classification.Continuation) {
                back++
                continue
            }
            if (verdict == Classification.CutOff) cut = request - back
            break
        }
        return cut
    }

    override fun close() {
        closed = true
    }

    private companion object {
        const val MAX_SEQUENCE_BYTES = 4
        const val BYTE_MASK = 0xFF
    }
}

private enum class Classification { Continuation, CutOff, Complete }

private const val CONTINUATION_MIN = 0x80
private const val LEAD_MIN = 0xC0
private const val THREE_BYTE_LEAD = 0xE0
private const val FOUR_BYTE_LEAD = 0xF0
private const val TAIL_BYTE_MASK = 0xFF
private const val TAIL_WINDOW = 3

/**
 * The byte [back] places from the end of a chunk: part of an unfinished run ([Continuation]), a
 * lead byte whose sequence runs past the chunk's end ([CutOff]), or something the cut need not
 * look behind ([Complete]).
 */
private fun classify(
    byte: Int,
    back: Int,
): Classification =
    when {
        byte < CONTINUATION_MIN -> Classification.Complete
        byte < LEAD_MIN -> Classification.Continuation
        else -> {
            val length =
                when {
                    byte >= FOUR_BYTE_LEAD -> 4
                    byte >= THREE_BYTE_LEAD -> 3
                    else -> 2
                }
            if (length > back) Classification.CutOff else Classification.Complete
        }
    }

/**
 * How many of the first [length] bytes at [start] end on a code point boundary: the whole run, or
 * the run minus a trailing sequence that its lead byte says is still unfinished.
 */
private fun completePrefix(
    bytes: ByteArray,
    start: Int,
    length: Int,
): Int {
    var back = 1
    while (back <= minOf(TAIL_WINDOW, length)) {
        when (classify(bytes[start + length - back].toInt() and TAIL_BYTE_MASK, back)) {
            Classification.Continuation -> back++
            Classification.CutOff -> return length - back
            Classification.Complete -> return length
        }
    }
    return length
}
