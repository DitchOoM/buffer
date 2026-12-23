package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CharsetDecoder
import java.nio.charset.CoderResult
import java.nio.charset.CodingErrorAction

/**
 * JVM implementation using java.nio.charset.CharsetDecoder with reusable CharBuffer.
 *
 * Key optimizations:
 * - CharsetDecoder is created once and reused via reset()
 * - CharBuffer is allocated once and reused for all decode() calls
 * - For heap buffers, uses zero-copy view via ByteBuffer.wrap()
 * - For direct buffers, uses the buffer directly
 * - Pending incomplete bytes are saved between decode() calls
 */
private class JvmStreamingStringDecoder(
    private val config: StreamingStringDecoderConfig,
) : StreamingStringDecoder {
    companion object {
        private val EMPTY_BYTE_BUFFER: ByteBuffer = ByteBuffer.allocate(0).asReadOnlyBuffer()

        /** Minimum capacity for the reusable scratch/combined ByteBuffer (8 KiB). */
        private const val DEFAULT_SCRATCH_BUFFER_SIZE = 8192
    }

    private val javaCharset =
        when (config.charset) {
            Charset.UTF8 -> Charsets.UTF_8
            Charset.UTF16 -> Charsets.UTF_16
            Charset.UTF16BigEndian -> Charsets.UTF_16BE
            Charset.UTF16LittleEndian -> Charsets.UTF_16LE
            Charset.ASCII -> Charsets.US_ASCII
            Charset.ISOLatin1 -> Charsets.ISO_8859_1
            Charset.UTF32 -> Charsets.UTF_32
            Charset.UTF32LittleEndian -> Charsets.UTF_32LE
            Charset.UTF32BigEndian -> Charsets.UTF_32BE
        }

    // The JDK's UTF-8 decoder reports an encoded surrogate (ED A0..BF xx) and a few other ill-formed runs as ONE
    // malformed region, and its UTF-16 decoders report a high surrogate together with the unit after it, so their own
    // REPLACE emits one U+FFFD (and swallows a good unit) where the Unicode "maximal subpart" rule, the WHATWG decoders,
    // readText and every other platform emit one per ill-formed subsequence. For those charsets + REPLACE the decoder
    // therefore reports and this class substitutes, measuring each ill-formed subsequence itself. That needs a decoder that
    // reports a malformed region at its start; Android's (ICU) decoders already consume it and keep a partial sequence in
    // their own state, and their own REPLACE is the maximal-subpart one, so there it is left to them.
    private val substituteUtf8 =
        decoderReportsMalformedAtItsStart && config.charset == Charset.UTF8 && config.onMalformedInput == DecoderErrorAction.REPLACE

    private val substituteUtf16 =
        decoderReportsMalformedAtItsStart &&
            (config.charset == Charset.UTF16 || config.charset == Charset.UTF16BigEndian || config.charset == Charset.UTF16LittleEndian) &&
            config.onMalformedInput == DecoderErrorAction.REPLACE

    private val substituteMalformed = substituteUtf8 || substituteUtf16

    private val decoder: CharsetDecoder =
        javaCharset.newDecoder().apply {
            onMalformedInput(if (substituteMalformed) CodingErrorAction.REPORT else config.onMalformedInput.toCodingErrorAction())
            onUnmappableCharacter(config.onUnmappableCharacter.toCodingErrorAction())
        }

    // Reusable CharBuffer for decoding output
    private val charBuffer: CharBuffer = CharBuffer.allocate(config.charBufferSize)

    // Pending incomplete bytes stored as a Long (max 7 bytes: UTF-32 can have up to 3 pending)
    private var pendingLong: Long = 0
    private var pendingCount = 0

    // Combined buffer for pending + new input
    private var combinedBuffer: ByteBuffer? = null

    override fun decode(
        buffer: ReadBuffer,
        destination: Appendable,
    ): Int {
        val remaining = buffer.remaining()
        if (remaining == 0 && pendingCount == 0) return 0

        var totalChars = 0

        // Create input ByteBuffer, prepending any pending bytes
        val byteBuffer =
            if (pendingCount > 0) {
                getCombinedByteBuffer(buffer, remaining)
            } else {
                getByteBuffer(buffer, remaining)
            }

        val startPosition = byteBuffer.position()

        while (byteBuffer.hasRemaining()) {
            charBuffer.clear()
            val result = decoder.decode(byteBuffer, charBuffer, false)

            // Append decoded characters
            charBuffer.flip()
            if (charBuffer.hasRemaining()) {
                val count = charBuffer.remaining()
                destination.append(charBuffer)
                totalChars += count
            }
            if (substituteMalformed && result.isMalformed) {
                totalChars += substituteIllFormed(byteBuffer, result.length(), destination)
                continue
            }

            when {
                result.isUnderflow -> {
                    // Save any remaining bytes as pending for next call
                    val unconsumed = byteBuffer.remaining()
                    if (unconsumed > 0) {
                        pendingCount = unconsumed
                        pendingLong = 0L
                        for (i in 0 until unconsumed) {
                            val maskedByte = byteBuffer.get().toLong() and Utf8Wire.BYTE_MASK.toLong()
                            pendingLong = pendingLong or (maskedByte shl (i * Utf8Wire.BITS_PER_BYTE))
                        }
                    } else {
                        pendingCount = 0
                    }
                    break
                }
                result.isOverflow -> {
                    // CharBuffer full; fall through to the loop condition to process more.
                    Unit
                }
                result.isMalformed || result.isUnmappable -> {
                    pendingCount = 0
                    handleCoderResult(result, buffer.position())
                }
            }
        }

        // Update source buffer position - consume all bytes from the original buffer
        buffer.position(buffer.position() + remaining)

        return totalChars
    }

    private fun getByteBuffer(
        buffer: ReadBuffer,
        remaining: Int,
    ): ByteBuffer {
        // Try to get zero-copy access (unwrap PooledBuffer if needed)
        val actual = buffer.unwrapFully()
        if (actual is BaseJvmBuffer) {
            val bb = actual.byteBuffer.asReadOnlyBuffer()
            (bb as java.nio.Buffer).position(buffer.position())
            (bb as java.nio.Buffer).limit(buffer.position() + remaining)
            return bb
        }

        // Check for managed array access
        val managedAccess = buffer.managedMemoryAccess
        if (managedAccess != null) {
            return ByteBuffer.wrap(
                managedAccess.backingArray,
                managedAccess.arrayOffset + buffer.position(),
                remaining,
            )
        }

        // Fallback: copy to temporary buffer
        var cb = combinedBuffer
        if (cb == null || cb.capacity() < remaining) {
            cb = ByteBuffer.allocate(maxOf(remaining, DEFAULT_SCRATCH_BUFFER_SIZE))
            combinedBuffer = cb
        }
        (cb as java.nio.Buffer).clear()

        // Copy data
        putRange(buffer, remaining, cb)
        (cb as java.nio.Buffer).flip()
        return cb
    }

    /** Puts the next [remaining] bytes of [buffer] into [into], a heap buffer with room for them. */
    private fun putRange(
        buffer: ReadBuffer,
        remaining: Int,
        into: ByteBuffer,
    ) {
        getRangeInto(buffer, buffer.position(), into.array(), into.arrayOffset() + into.position(), remaining)
        (into as java.nio.Buffer).position(into.position() + remaining)
    }

    private fun getCombinedByteBuffer(
        buffer: ReadBuffer,
        remaining: Int,
    ): ByteBuffer {
        val totalSize = pendingCount + remaining

        // Ensure combined buffer is large enough
        var cb = combinedBuffer
        if (cb == null || cb.capacity() < totalSize) {
            cb = ByteBuffer.allocate(maxOf(totalSize, DEFAULT_SCRATCH_BUFFER_SIZE))
            combinedBuffer = cb
        }
        (cb as java.nio.Buffer).clear()

        // Add pending bytes first (unpack from Long)
        for (i in 0 until pendingCount) {
            cb.put(((pendingLong ushr (i * Utf8Wire.BITS_PER_BYTE)) and Utf8Wire.BYTE_MASK.toLong()).toByte())
        }
        pendingCount = 0

        // Add new bytes
        putRange(buffer, remaining, cb)
        (cb as java.nio.Buffer).flip()
        return cb
    }

    override fun finish(destination: Appendable): Int {
        var totalChars = 0

        // If there are pending bytes, try to decode them with endOfInput=true
        if (pendingCount > 0) {
            // Unpack pending Long into a temporary ByteBuffer
            var cb = combinedBuffer
            if (cb == null || cb.capacity() < pendingCount) {
                cb = ByteBuffer.allocate(maxOf(pendingCount, DEFAULT_SCRATCH_BUFFER_SIZE))
                combinedBuffer = cb
            }
            (cb as java.nio.Buffer).clear()
            for (i in 0 until pendingCount) {
                cb.put(((pendingLong ushr (i * Utf8Wire.BITS_PER_BYTE)) and Utf8Wire.BYTE_MASK.toLong()).toByte())
            }
            (cb as java.nio.Buffer).flip()
            val byteBuffer = cb
            pendingCount = 0

            while (true) {
                charBuffer.clear()
                val result = decoder.decode(byteBuffer, charBuffer, true)

                charBuffer.flip()
                if (charBuffer.hasRemaining()) {
                    val count = charBuffer.remaining()
                    destination.append(charBuffer)
                    totalChars += count
                }

                if (substituteMalformed && result.isMalformed) {
                    totalChars += substituteIllFormed(byteBuffer, result.length(), destination)
                    continue
                }
                if (result.isMalformed || result.isUnmappable) {
                    handleCoderResult(result, -1)
                }
                if (!result.isOverflow) break
            }
        } else {
            // Signal end of input with empty buffer
            charBuffer.clear()
            decoder.decode(EMPTY_BYTE_BUFFER.duplicate(), charBuffer, true)

            charBuffer.flip()
            if (charBuffer.hasRemaining()) {
                val count = charBuffer.remaining()
                destination.append(charBuffer)
                totalChars += count
            }
        }

        // Flush any remaining output
        charBuffer.clear()
        val flushResult = decoder.flush(charBuffer)
        charBuffer.flip()
        if (charBuffer.hasRemaining()) {
            val count = charBuffer.remaining()
            destination.append(charBuffer)
            totalChars += count
        }

        if (flushResult.isMalformed || flushResult.isUnmappable) {
            handleCoderResult(flushResult, -1)
        }

        return totalChars
    }

    override fun reset() {
        decoder.reset()
        charBuffer.clear()
        pendingLong = 0L
        pendingCount = 0
    }

    override fun close() {
        // Nothing to close - decoder and charBuffer are managed by GC
    }

    /**
     * Writes one U+FFFD for the ill-formed subsequence at [bytes]'s position and steps past it. Returns 1.
     * UTF-8: per the Unicode standard (3.9, "maximal subpart") the subsequence is the longest prefix that is the start
     * of some well-formed sequence, and at least one byte. UTF-16: one code unit (the JDK's [reported] length of 2 for
     * a high surrogate includes the unit after it, which is good); an odd trailing byte is one byte.
     */
    private fun substituteIllFormed(
        bytes: ByteBuffer,
        reported: Int,
        destination: Appendable,
    ): Int {
        destination.append('\uFFFD')
        val at = bytes.position()
        // Always past at least one byte: a decoder that reported a zero length must not loop on the same input.
        val skip = if (substituteUtf8) illFormedSubpartLength(bytes, at) else minOf(maxOf(reported, 1), 2)
        (bytes as java.nio.Buffer).position(at + skip)
        return 1
    }

    /** Length of the maximal prefix of a well-formed sequence starting at [at]; 1 when the lead byte itself is invalid. */
    @Suppress("MagicNumber", "ReturnCount")
    private fun illFormedSubpartLength(
        bytes: ByteBuffer,
        at: Int,
    ): Int {
        val lead = bytes.get(at).toInt() and Utf8Wire.BYTE_MASK
        val continuations: Int
        var lower = Utf8Wire.CONTINUATION_MARKER
        var upper = 0xBF
        when (lead) {
            in 0xC2..0xDF -> continuations = 1
            in 0xE0..0xEF -> {
                continuations = 2
                if (lead == 0xE0) lower = 0xA0
                if (lead == 0xED) upper = 0x9F
            }
            in 0xF0..0xF4 -> {
                continuations = 3
                if (lead == 0xF0) lower = 0x90
                if (lead == 0xF4) upper = 0x8F
            }
            else -> return 1
        }
        var length = 1
        // per-byte: at most three bytes of a cut UTF-8 character
        while (length <= continuations && at + length < bytes.limit()) {
            val b = bytes.get(at + length).toInt() and Utf8Wire.BYTE_MASK
            if (b < lower || b > upper) break
            lower = Utf8Wire.CONTINUATION_MARKER
            upper = 0xBF
            length++
        }
        return length
    }

    private fun handleCoderResult(
        result: CoderResult,
        position: Int,
    ) {
        if (result.isMalformed) {
            throw CharacterDecodingException(
                "Malformed input of length ${result.length()}",
                position,
            )
        }
        if (result.isUnmappable) {
            throw CharacterDecodingException(
                "Unmappable character of length ${result.length()}",
                position,
            )
        }
    }
}

private fun DecoderErrorAction.toCodingErrorAction(): CodingErrorAction =
    when (this) {
        DecoderErrorAction.REPORT -> CodingErrorAction.REPORT
        DecoderErrorAction.REPLACE -> CodingErrorAction.REPLACE
    }

// ktlint (no .editorconfig) collapses this expression body onto one line, so it cannot be wrapped.
@Suppress("MaxLineLength")
actual fun StreamingStringDecoder(config: StreamingStringDecoderConfig): StreamingStringDecoder = JvmStreamingStringDecoder(config)
