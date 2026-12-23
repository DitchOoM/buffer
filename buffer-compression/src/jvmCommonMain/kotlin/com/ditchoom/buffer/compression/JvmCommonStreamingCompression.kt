package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BaseJvmBuffer
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.unwrapFully
import java.nio.Buffer
import java.nio.ByteBuffer
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

// Helper to unwrap PooledBuffer/TrackedSlice and access the underlying ByteBuffer.
private fun ReadWriteBuffer.jvmByteBuffer() = ((this as ReadBuffer).unwrapFully() as BaseJvmBuffer).byteBuffer

private fun ReadBuffer.jvmByteBufferOrNull(): ByteBuffer? = (unwrapFully() as? BaseJvmBuffer)?.byteBuffer

// =============================================================================
// Factory Functions
// =============================================================================

actual fun StreamingCompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    bufferFactory: BufferFactory,
    outputBufferSize: ByteCount,
    windowBits: WindowBits,
    dictionary: ReadBuffer?,
): StreamingCompressor {
    requireDictionarySupport(algorithm, dictionary)
    val outBytes = outputBufferSize.toIntOrThrow()
    return when (algorithm) {
        CompressionAlgorithm.Gzip -> JvmGzipStreamingCompressor(level, bufferFactory, outBytes)
        CompressionAlgorithm.Deflate ->
            JvmDeflateStreamingCompressor(level, nowrap = false, bufferFactory, outBytes, dictionary)
        CompressionAlgorithm.Raw ->
            JvmDeflateStreamingCompressor(level, nowrap = true, bufferFactory, outBytes, dictionary)
    }
}

actual fun StreamingDecompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    outputBufferSize: ByteCount,
    expectedSize: ByteCount,
    dictionary: ReadBuffer?,
): StreamingDecompressor {
    requireDictionarySupport(algorithm, dictionary)
    val outBytes = outputBufferSize.toIntOrThrow()
    val expectedBytes = expectedSize.toIntOrThrow()
    return when (algorithm) {
        CompressionAlgorithm.Gzip -> JvmGzipStreamingDecompressor(bufferFactory, outBytes, expectedBytes)
        CompressionAlgorithm.Deflate ->
            JvmInflateStreamingDecompressor(algorithm, bufferFactory, outBytes, expectedBytes, dictionary)
        CompressionAlgorithm.Raw ->
            JvmInflateStreamingDecompressor(algorithm, bufferFactory, outBytes, expectedBytes, dictionary)
    }
}

// =============================================================================
// Shared Helpers - ByteBuffer overloads require JDK 11+ / Android API 35+
// =============================================================================

/**
 * Sets deflater input from a ReadBuffer, using ByteBuffer when available.
 */
private fun Deflater.setInputFrom(buffer: ReadBuffer) {
    val remaining = buffer.remaining()
    val byteBuffer = buffer.jvmByteBufferOrNull()

    if (byteBuffer != null) {
        try {
            setInput(byteBuffer)
            return
        } catch (_: NoSuchMethodError) {
            // ByteBuffer overload not available (JDK < 11), use fallback
        }

        // Fallback: use array if available
        if (byteBuffer.hasArray()) {
            setInput(byteBuffer.array(), byteBuffer.arrayOffset() + byteBuffer.position(), remaining)
            (byteBuffer as Buffer).position(byteBuffer.position() + remaining)
            return
        }

        // Fallback: copy to byte array
        val data = ByteArray(remaining)
        byteBuffer.get(data)
        setInput(data)
    } else {
        setInput(buffer.readByteArray(remaining))
    }
}

/**
 * Gives [input] to the deflater for [deflate] only. A `Deflater` holds on to the last `ByteBuffer` it was given and asks it again for its
 * remaining bytes at the next flush or finish, when it is the caller's again and may hold others.
 */
private inline fun Deflater.lend(
    input: ReadBuffer,
    deflate: () -> Unit,
) {
    try {
        setInputFrom(input)
        deflate()
    } finally {
        setInput(NO_BYTES)
    }
}

@Suppress("NoByteArrayInProd") // java.util.zip.Deflater.setInput
private val NO_BYTES = ByteArray(0)

/**
 * Deflates into a ByteBuffer, using the most efficient method available.
 */
private fun Deflater.deflateInto(
    buffer: ByteBuffer,
    flushMode: Int = Deflater.NO_FLUSH,
): Int {
    try {
        return deflate(buffer, flushMode)
    } catch (_: NoSuchMethodError) {
        // ByteBuffer overload not available (JDK < 11), use fallback
    }

    // Fallback: use array if available
    if (buffer.hasArray()) {
        val offset = buffer.arrayOffset() + buffer.position()
        val count = deflateArray(buffer.array(), offset, buffer.remaining(), flushMode)
        (buffer as Buffer).position(buffer.position() + count)
        return count
    }

    // Fallback: use temp array
    val temp = ByteArray(buffer.remaining())
    val count = deflateArray(temp, 0, temp.size, flushMode)
    buffer.put(temp, 0, count)
    return count
}

/**
 * Array-based deflate that sidesteps an Android <= 21 ART quirk: the 4-arg
 * `deflate(b, off, len, NO_FLUSH)` overload does not drain buffered data during the
 * finish phase on old ART (it emits only the header), whereas the 3-arg
 * `deflate(b, off, len)` does. On the JDK and ART >= API 29 the two are identical, so
 * this only changes behavior on the affected old devices. The explicit flush overload
 * is still used for SYNC_FLUSH, which the 3-arg form cannot express.
 */
private fun Deflater.deflateArray(
    b: ByteArray,
    off: Int,
    len: Int,
    flushMode: Int,
): Int = if (flushMode == Deflater.NO_FLUSH) deflate(b, off, len) else deflate(b, off, len, flushMode)

/**
 * Sets inflater input from a ReadBuffer, using ByteBuffer when available.
 */
private fun Inflater.setInputFrom(buffer: ReadBuffer) {
    val remaining = buffer.remaining()
    if (remaining == 0) return

    val byteBuffer = buffer.jvmByteBufferOrNull()

    if (byteBuffer != null) {
        try {
            setInput(byteBuffer)
            return
        } catch (_: NoSuchMethodError) {
            // ByteBuffer overload not available (JDK < 11), use fallback
        }

        // Fallback: use array if available
        if (byteBuffer.hasArray()) {
            setInput(byteBuffer.array(), byteBuffer.arrayOffset() + byteBuffer.position(), remaining)
            (byteBuffer as Buffer).position(byteBuffer.position() + remaining)
            return
        }

        // Fallback: copy to byte array
        val data = ByteArray(remaining)
        byteBuffer.get(data)
        setInput(data)
    } else {
        setInput(buffer.readByteArray(remaining))
    }
}

/**
 * Inflates into a ByteBuffer, using the most efficient method available. Corrupt input
 * ([DataFormatException]) becomes the [CompressionException] every backend raises for it.
 */
private fun Inflater.inflateInto(buffer: ByteBuffer): Int =
    try {
        inflateIntoUnchecked(buffer)
    } catch (corrupt: DataFormatException) {
        throw CompressionException("Corrupt compressed data: ${corrupt.message}", corrupt)
    }

private fun Inflater.inflateIntoUnchecked(buffer: ByteBuffer): Int {
    try {
        return inflate(buffer)
    } catch (_: NoSuchMethodError) {
        // ByteBuffer overload not available (JDK < 11), use fallback
    }

    // Fallback: use array if available
    if (buffer.hasArray()) {
        val count = inflate(buffer.array(), buffer.arrayOffset() + buffer.position(), buffer.remaining())
        (buffer as Buffer).position(buffer.position() + count)
        return count
    }

    // Fallback: use temp array
    val temp = ByteArray(buffer.remaining())
    val count = inflate(temp)
    buffer.put(temp, 0, count)
    return count
}

/**
 * Updates CRC from a ReadBuffer without consuming the buffer.
 * Returns the number of bytes processed.
 */
private fun CRC32.updateFrom(buffer: ReadBuffer): Int {
    val remaining = buffer.remaining()
    val byteBuffer = buffer.jvmByteBufferOrNull()
    val savedPosition = buffer.position()

    if (byteBuffer != null) {
        try {
            @Suppress("Since15")
            update(byteBuffer)
            buffer.position(savedPosition)
            return remaining
        } catch (_: NoSuchMethodError) {
            // ByteBuffer overload not available (Java 8 / Android < API 26)
        }

        // Fallback: use array if available
        if (byteBuffer.hasArray()) {
            update(byteBuffer.array(), byteBuffer.arrayOffset() + byteBuffer.position(), remaining)
            buffer.position(savedPosition)
            return remaining
        }
    }

    // Fallback: read to byte array
    update(buffer.readByteArray(remaining))
    buffer.position(savedPosition)
    return remaining
}

/**
 * Materializes an optional dictionary [ReadBuffer] into an owned JVM [ByteBuffer], consuming
 * the source buffer fully (the "consume once, retain internally" contract on
 * [StreamingCompressor.Companion.create] / [StreamingDecompressor.Companion.create]). The
 * returned buffer is re-applied across multiple reset() cycles by rewinding it before each
 * use — see [setDictionaryFrom].
 */
private fun BufferFactory.materializeDictionary(dictionary: ReadBuffer?): ByteBuffer? {
    if (dictionary == null) return null
    val owned = allocate(dictionary.remaining().bytes)
    owned.write(dictionary)
    owned.resetForRead()
    return (owned as ReadBuffer).jvmByteBufferOrNull()
        ?: error("BufferFactory allocation did not produce a JVM-backed buffer")
}

/**
 * Sets [dictionary] as the preset dictionary, using the ByteBuffer overload (JDK 11+ /
 * Android API 35+) when available, with the same array/copy fallback chain as [setInputFrom].
 * Rewinds [dictionary] first so it can be reapplied across multiple calls (e.g. after
 * [Deflater.reset] / [Inflater.reset], which do not retain a previously set dictionary).
 */
private fun Deflater.setDictionaryFrom(dictionary: ByteBuffer) {
    dictionary.rewind()
    try {
        setDictionary(dictionary)
        return
    } catch (_: NoSuchMethodError) {
        // ByteBuffer overload not available (JDK < 11), use fallback
    }
    if (dictionary.hasArray()) {
        setDictionary(dictionary.array(), dictionary.arrayOffset(), dictionary.remaining())
        return
    }
    val data = ByteArray(dictionary.remaining())
    dictionary.get(data)
    setDictionary(data)
}

/**
 * See [Deflater.setDictionaryFrom]. `Inflater.setDictionary` throws a bare
 * [IllegalArgumentException] when the dictionary's Adler-32 does not match the stream header; that
 * is bad input, so it becomes the [CompressionException] the zlib backends raise for it.
 */
private fun Inflater.setDictionaryFrom(dictionary: ByteBuffer) {
    try {
        setDictionaryOrThrowMismatch(dictionary)
    } catch (mismatch: IllegalArgumentException) {
        throw CompressionException("Dictionary does not match the one the stream was compressed with", mismatch)
    }
}

private fun Inflater.setDictionaryOrThrowMismatch(dictionary: ByteBuffer) {
    dictionary.rewind()
    try {
        setDictionary(dictionary)
        return
    } catch (_: NoSuchMethodError) {
        // ByteBuffer overload not available (JDK < 11), use fallback
    }
    if (dictionary.hasArray()) {
        setDictionary(dictionary.array(), dictionary.arrayOffset(), dictionary.remaining())
        return
    }
    val data = ByteArray(dictionary.remaining())
    dictionary.get(data)
    setDictionary(data)
}

/**
 * Emits a partial buffer if it has data.
 */
private inline fun emitPartialBuffer(
    output: ReadWriteBuffer?,
    onOutput: (ReadBuffer) -> Unit,
): Boolean {
    if (output == null) return false
    val buffer = output.jvmByteBuffer()
    if (buffer.position() > 0) {
        output.resetForRead()
        onOutput(output)
        return true
    }
    return false
}

/**
 * Emits [output] if it holds data, otherwise frees it. Use at every point where a retained
 * `currentOutput` is being finalized or discarded (finish/flush/reset/close): a
 * [StreamingCompressor]/[StreamingDecompressor] allocates an output buffer *before* it knows
 * whether the codec will produce bytes, so the sync-flush and end-of-stream steps routinely
 * leave an allocated-but-empty buffer behind (notably the permessage-deflate `00 00 FF FF`
 * marker inflate, which yields zero bytes when the message ended on a buffer boundary).
 * [emitPartialBuffer] alone skips that empty buffer; nulling the field then leaked one
 * output-sized allocation per operation under explicit-free factories (deterministic
 * FfmBuffer, native NativeBuffer, direct ByteBuffer) — ~1 GiB of direct memory across an
 * Autobahn category-12 no-context-takeover run. GC-managed factories masked it.
 */
private inline fun emitOrFreePartialBuffer(
    output: ReadWriteBuffer?,
    onOutput: (ReadBuffer) -> Unit,
) {
    if (!emitPartialBuffer(output, onOutput)) output?.freeIfNeeded()
}

/**
 * Drains the deflater with SYNC_FLUSH mode, producing complete deflate blocks.
 * Returns the final output buffer (which may be null or partially filled).
 */
private inline fun drainDeflaterSyncFlush(
    deflater: Deflater,
    bufferFactory: BufferFactory,
    outputBufferSize: Int,
    currentOutput: ReadWriteBuffer?,
    onOutput: (ReadBuffer) -> Unit,
): ReadWriteBuffer? {
    var output = currentOutput
    while (true) {
        if (output == null) {
            output = bufferFactory.allocate(outputBufferSize.bytes)
        }

        val buffer = output.jvmByteBuffer()
        val count = deflater.deflateInto(buffer, Deflater.SYNC_FLUSH)

        if (count > 0 && buffer.remaining() == 0) {
            output.resetForRead()
            onOutput(output)
            output = null
        } else {
            // Output buffer not filled, flush is complete
            break
        }
    }
    emitOrFreePartialBuffer(output, onOutput)
    return null
}

// =============================================================================
// Compressors
// =============================================================================

private class JvmDeflateStreamingCompressor(
    level: CompressionLevel,
    nowrap: Boolean,
    override val bufferFactory: BufferFactory,
    private val outputBufferSize: Int,
    dictionary: ReadBuffer? = null,
) : StreamingCompressor {
    private val deflater = Deflater(level.value, nowrap)
    private val dictionaryBuffer: ByteBuffer? = bufferFactory.materializeDictionary(dictionary)
    private var currentOutput: ReadWriteBuffer? = null
    private var closed = false

    init {
        // Must be set immediately after construction, before the first deflate() call.
        dictionaryBuffer?.let { deflater.setDictionaryFrom(it) }
    }

    override fun compress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        check(!closed) { "Compressor is closed" }
        deflater.lend(input) { drainDeflater(onOutput) }
    }

    override fun flush(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        currentOutput = drainDeflaterSyncFlush(deflater, bufferFactory, outputBufferSize, currentOutput, onOutput)
    }

    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        deflater.finish()
        drainDeflaterFinishing(onOutput)
        emitOrFreePartialBuffer(currentOutput, onOutput)
        currentOutput = null
    }

    override fun reset() {
        deflater.reset()
        // deflateReset does not retain a previously set dictionary; reapply immediately,
        // before any subsequent deflate() call.
        dictionaryBuffer?.let { deflater.setDictionaryFrom(it) }
        currentOutput?.freeIfNeeded()
        currentOutput = null
    }

    override fun close() {
        if (!closed) {
            deflater.end()
            currentOutput?.freeIfNeeded()
            currentOutput = null
            closed = true
        }
    }

    private fun drainDeflater(onOutput: (ReadBuffer) -> Unit) {
        while (!deflater.needsInput()) {
            if (currentOutput == null) {
                currentOutput = bufferFactory.allocate(outputBufferSize.bytes)
            }

            val output = currentOutput!!
            val buffer = output.jvmByteBuffer()
            val count = deflater.deflateInto(buffer)

            when {
                count > 0 && buffer.remaining() == 0 -> {
                    output.resetForRead()
                    onOutput(output)
                    currentOutput = null
                }
                count == 0 -> break
            }
        }
    }

    private fun drainDeflaterFinishing(onOutput: (ReadBuffer) -> Unit) {
        while (!deflater.finished()) {
            if (currentOutput == null) {
                currentOutput = bufferFactory.allocate(outputBufferSize.bytes)
            }

            val output = currentOutput!!
            val buffer = output.jvmByteBuffer()
            val count = deflater.deflateInto(buffer)

            when {
                count > 0 && buffer.remaining() == 0 -> {
                    output.resetForRead()
                    onOutput(output)
                    currentOutput = null
                }
                count == 0 -> {
                    if (deflater.needsInput()) break
                }
            }
        }
    }
}

private class JvmGzipStreamingCompressor(
    level: CompressionLevel,
    override val bufferFactory: BufferFactory,
    private val outputBufferSize: Int,
) : StreamingCompressor {
    private val deflater = Deflater(level.value, true)
    private val crc = CRC32()
    private var currentOutput: ReadWriteBuffer? = null
    private var totalInputBytes = 0L
    private var headerWritten = false
    private var closed = false

    override fun compress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        check(!closed) { "Compressor is closed" }

        if (!headerWritten) {
            onOutput(bufferFactory.allocateGzipHeader())
            headerWritten = true
        }

        totalInputBytes += crc.updateFrom(input)
        deflater.lend(input) { drainDeflater(onOutput) }
    }

    override fun flush(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        currentOutput = drainDeflaterSyncFlush(deflater, bufferFactory, outputBufferSize, currentOutput, onOutput)
    }

    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }

        if (!headerWritten) {
            onOutput(bufferFactory.allocateGzipHeader())
        }

        deflater.finish()
        drainDeflaterFinishing(onOutput)
        emitOrFreePartialBuffer(currentOutput, onOutput)

        // Write trailer (8 bytes)
        val trailerBuffer = bufferFactory.allocate(8.bytes)
        val isize = (totalInputBytes and GzipFormat.LOW_32_BITS_MASK).toInt()
        trailerBuffer.writeLong(gzipTrailerLong(crc.value.toInt(), isize))
        trailerBuffer.resetForRead()
        onOutput(trailerBuffer)
        currentOutput = null
    }

    override fun reset() {
        deflater.reset()
        crc.reset()
        totalInputBytes = 0L
        headerWritten = false
        currentOutput?.freeIfNeeded()
        currentOutput = null
    }

    override fun close() {
        if (!closed) {
            deflater.end()
            currentOutput?.freeIfNeeded()
            currentOutput = null
            closed = true
        }
    }

    private fun drainDeflater(onOutput: (ReadBuffer) -> Unit) {
        while (!deflater.needsInput()) {
            if (currentOutput == null) {
                currentOutput = bufferFactory.allocate(outputBufferSize.bytes)
            }

            val output = currentOutput!!
            val buffer = output.jvmByteBuffer()
            val count = deflater.deflateInto(buffer)

            when {
                count > 0 && buffer.remaining() == 0 -> {
                    output.resetForRead()
                    onOutput(output)
                    currentOutput = null
                }
                count == 0 -> break
            }
        }
    }

    private fun drainDeflaterFinishing(onOutput: (ReadBuffer) -> Unit) {
        while (!deflater.finished()) {
            if (currentOutput == null) {
                currentOutput = bufferFactory.allocate(outputBufferSize.bytes)
            }

            val output = currentOutput!!
            val buffer = output.jvmByteBuffer()
            val count = deflater.deflateInto(buffer)

            when {
                count > 0 && buffer.remaining() == 0 -> {
                    output.resetForRead()
                    onOutput(output)
                    currentOutput = null
                }
                count == 0 -> {
                    if (deflater.needsInput()) break
                }
            }
        }
    }
}

// =============================================================================
// Decompressors
// =============================================================================

/**
 * An [Inflater] that writes into buffers of [bufferFactory] and passes each one on when it is full. Between two calls it holds no output
 * that zlib still owes: a call goes on until zlib leaves room in the buffer.
 */
private class InflaterOutput(
    nowrap: Boolean,
    private val bufferFactory: BufferFactory,
    private val size: Int,
    private val dictionary: ByteBuffer?,
) {
    private val inflater = Inflater(nowrap)
    private var output: ReadWriteBuffer? = null

    val finished: Boolean get() = inflater.finished()

    /**
     * Inflates what [input] holds, and leaves [input] behind the last byte zlib took. [produced] is told where new output lies in the
     * buffer it is in, before that buffer is passed on.
     */
    inline fun inflate(
        input: ReadBuffer,
        produced: (buffer: ByteBuffer, from: Int) -> Unit,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        val end = input.limit()
        inflater.setInputFrom(input)
        while (!inflater.finished()) {
            val output = this.output ?: bufferFactory.allocate(size.bytes).also { this.output = it }
            val buffer = output.jvmByteBuffer()
            val from = buffer.position()
            val count = inflater.inflateInto(buffer)
            if (count > 0) produced(buffer, from)
            if (buffer.remaining() == 0) {
                this.output = null
                output.resetForRead()
                onOutput(output)
            } else if (inflater.needsDictionary()) {
                inflater.setDictionaryFrom(dictionary ?: throw CompressionException("Dictionary required"))
            } else if (count == 0 || inflater.needsInput()) {
                break
            }
        }
        // The ByteBuffer overload left the position here already; the array one took everything at once.
        input.position(end - inflater.remaining)
    }

    /** Passes on the buffer that is partly full. */
    inline fun drain(onOutput: (ReadBuffer) -> Unit) {
        val partial = output
        output = null
        emitOrFreePartialBuffer(partial, onOutput)
    }

    /** Whether [closing] leads to the end, with no output on the way and no byte left over. */
    fun endsWith(closing: ByteArray): Boolean {
        inflater.setInput(closing)
        val count =
            try {
                inflater.inflate(ByteArray(1))
            } catch (_: DataFormatException) {
                return false
            }
        return count == 0 && inflater.finished() && inflater.remaining == 0
    }

    /** Raw deflate cannot ask for a dictionary, so it is given one before its first byte; zlib asks. */
    fun giveDictionary() {
        if (dictionary != null) inflater.setDictionaryFrom(dictionary)
    }

    /** Ready for the next stream; output of this one that was not passed on is freed. */
    fun restart() {
        inflater.reset()
        free(output)
    }

    /** Ready for the next member of the same output. */
    fun nextMember() = inflater.reset()

    fun end() {
        inflater.end()
        free(output)
    }

    private fun free(unread: ReadWriteBuffer?) {
        output = null
        unread?.freeIfNeeded()
    }
}

private fun outputSize(
    outputBufferSize: Int,
    expectedSize: Int,
): Int = if (expectedSize > 0) minOf(expectedSize, outputBufferSize) else outputBufferSize

private class JvmInflateStreamingDecompressor(
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    outputBufferSize: Int,
    expectedSize: Int,
    dictionary: ReadBuffer? = null,
) : EndCheckedDecompressor(algorithm, bufferFactory) {
    private val raw = algorithm == CompressionAlgorithm.Raw
    private val inflater =
        InflaterOutput(raw, bufferFactory, outputSize(outputBufferSize, expectedSize), bufferFactory.materializeDictionary(dictionary))
    private var unread = 0L

    init {
        if (raw) inflater.giveDictionary()
    }

    override fun inflate(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        if (!inflater.finished) inflater.inflate(input, { _, _ -> }, onOutput)
        unread += input.remaining()
    }

    override fun drain(onOutput: (ReadBuffer) -> Unit) = inflater.drain(onOutput)

    override fun stands(closing: ByteArray): InflaterStand =
        when {
            inflater.finished -> InflaterStand.AtEnd(unread)
            closing.isNotEmpty() && inflater.endsWith(closing) -> InflaterStand.AtFlush
            else -> InflaterStand.Midway
        }

    override fun restart() {
        unread = 0L
        inflater.restart()
        if (raw) inflater.giveDictionary()
    }

    override fun free() = inflater.end()
}

/**
 * Gzip (RFC 1952) around a raw inflater, whichever way the stream is cut into chunks: header, body, checksum and length, and again for each
 * further member. `java.util.zip` has no such form that can wait for input.
 */
private class JvmGzipStreamingDecompressor(
    bufferFactory: BufferFactory,
    outputBufferSize: Int,
    expectedSize: Int,
) : EndCheckedDecompressor(CompressionAlgorithm.Gzip, bufferFactory) {
    private enum class Part { Header, Body, Trailer }

    private val inflater = InflaterOutput(nowrap = true, bufferFactory, outputSize(outputBufferSize, expectedSize), dictionary = null)
    private val header = GzipHeaderReader()
    private val crc = CRC32()
    private var part = Part.Header
    private var size = 0L
    private var trailer = 0L
    private var trailerBytes = 0
    private var betweenMembers = false

    override fun inflate(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        while (input.hasRemaining()) {
            when (part) {
                Part.Header -> {
                    betweenMembers = false
                    if (header.read(input)) part = Part.Body
                }
                Part.Body -> {
                    inflater.inflate(input, ::check, onOutput)
                    if (inflater.finished) part = Part.Trailer
                }
                Part.Trailer -> readTrailer(input)
            }
        }
    }

    private fun check(
        buffer: ByteBuffer,
        from: Int,
    ) {
        val end = buffer.position()
        val limit = buffer.limit()
        (buffer as Buffer).limit(end)
        (buffer as Buffer).position(from)
        crc.update(buffer)
        (buffer as Buffer).limit(limit)
        size += end - from
    }

    /** Eight bytes, lowest first: the checksum and the length (modulo 2^32) of the member's plain bytes. */
    private fun readTrailer(input: ReadBuffer) {
        // per-byte: eight bytes that any chunk may cut
        while (input.hasRemaining() && trailerBytes < Long.SIZE_BYTES) {
            trailer = trailer or ((input.readByte().toLong() and 0xFF) shl (Byte.SIZE_BITS * trailerBytes++))
        }
        if (trailerBytes < Long.SIZE_BYTES) return
        if (trailer and GzipFormat.LOW_32_BITS_MASK != crc.value) throw CompressionException("Corrupt compressed data: wrong gzip checksum")
        if (trailer ushr Int.SIZE_BITS != size and GzipFormat.LOW_32_BITS_MASK) {
            throw CompressionException("Corrupt compressed data: wrong gzip length")
        }
        inflater.nextMember()
        startMember()
        betweenMembers = true
    }

    private fun startMember() {
        header.restart()
        crc.reset()
        part = Part.Header
        size = 0L
        trailer = 0L
        trailerBytes = 0
        betweenMembers = false
    }

    override fun drain(onOutput: (ReadBuffer) -> Unit) = inflater.drain(onOutput)

    override fun stands(closing: ByteArray): InflaterStand = if (betweenMembers) InflaterStand.AtEnd(0L) else InflaterStand.Midway

    override fun restart() {
        inflater.restart()
        startMember()
    }

    override fun free() = inflater.end()
}

/** Reads one gzip header (RFC 1952 section 2.3) from chunks of any size. */
private class GzipHeaderReader {
    private enum class Field { Fixed, ExtraLength, Extra, Name, Comment, Check, Done }

    private val crc = CRC32()
    private var field = Field.Fixed
    private var fieldBytes = 0
    private var flags = 0
    private var number = 0

    fun restart() {
        crc.reset()
        flags = 0
        enter(Field.Fixed)
    }

    /** Whether the header is complete; [input] is then at the first byte behind it. */
    fun read(input: ReadBuffer): Boolean {
        // per-byte: a header is a few short fields, two of them end at a zero byte, and any chunk may cut it
        while (field != Field.Done && input.hasRemaining()) take(input.readByte().toInt() and GzipFormat.BYTE_MASK)
        return field == Field.Done
    }

    private fun take(byte: Int) {
        if (field != Field.Check) crc.update(byte)
        val at = fieldBytes++
        when (field) {
            Field.Fixed -> takeFixed(at, byte)
            Field.ExtraLength -> if (takeNumber(at, byte)) enter(if (number == 0) after(Field.Extra) else Field.Extra)
            Field.Extra -> if (fieldBytes == number) enter(after(Field.Extra))
            Field.Name, Field.Comment -> if (byte == 0) enter(after(field))
            Field.Check ->
                if (takeNumber(at, byte)) {
                    if (number != (crc.value and LOW_16_BITS).toInt()) {
                        throw CompressionException("Corrupt compressed data: wrong gzip header checksum")
                    }
                    enter(Field.Done)
                }
            Field.Done -> Unit
        }
    }

    private fun takeFixed(
        at: Int,
        byte: Int,
    ) {
        when (at) {
            0 -> if (byte != GzipFormat.MAGIC shr GzipFormat.HI_BYTE_SHIFT) throw CompressionException("Invalid gzip magic number")
            1 -> if (byte != GzipFormat.MAGIC and GzipFormat.BYTE_MASK) throw CompressionException("Invalid gzip magic number")
            2 -> if (byte != DEFLATE_METHOD) throw CompressionException("Unknown gzip compression method $byte")
            GzipFormat.FLAG_BYTE_INDEX -> {
                if (byte and RESERVED_FLAGS != 0) throw CompressionException("Unknown gzip header flags")
                flags = byte
            }
            GzipFormat.HEADER_BYTES - 1 -> enter(after(Field.Fixed))
        }
    }

    /** Adds the byte to a number of two bytes, lowest first; whether it is complete. */
    private fun takeNumber(
        at: Int,
        byte: Int,
    ): Boolean {
        number = if (at == 0) byte else number or (byte shl GzipFormat.HI_BYTE_SHIFT)
        return at == 1
    }

    private fun enter(next: Field) {
        field = next
        fieldBytes = 0
    }

    /** The next field that the flags announce. */
    private fun after(done: Field): Field =
        when {
            done < Field.ExtraLength && flags and GzipFormat.FLAG_FEXTRA != 0 -> Field.ExtraLength
            done < Field.Name && flags and GzipFormat.FLAG_FNAME != 0 -> Field.Name
            done < Field.Comment && flags and GzipFormat.FLAG_FCOMMENT != 0 -> Field.Comment
            done < Field.Check && flags and GzipFormat.FLAG_FHCRC != 0 -> Field.Check
            else -> Field.Done
        }

    private companion object {
        const val DEFLATE_METHOD = 8
        const val RESERVED_FLAGS = 0xE0
        const val LOW_16_BITS = 0xFFFFL
    }
}

// =============================================================================
// Suspending Variants (wrap sync implementations)
// =============================================================================

actual fun SuspendingStreamingCompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    bufferFactory: BufferFactory,
    dictionary: ReadBuffer?,
): SuspendingStreamingCompressor =
    SyncWrappingSuspendingCompressor(
        StreamingCompressor.create(algorithm, level, bufferFactory, dictionary = dictionary),
    )

actual fun SuspendingStreamingDecompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    dictionary: ReadBuffer?,
): SuspendingStreamingDecompressor =
    SyncWrappingSuspendingDecompressor(
        StreamingDecompressor.create(algorithm, bufferFactory, dictionary = dictionary),
    )
