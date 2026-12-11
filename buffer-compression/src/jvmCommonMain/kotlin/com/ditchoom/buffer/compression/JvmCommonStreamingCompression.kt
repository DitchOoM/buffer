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
            JvmInflateStreamingDecompressor(nowrap = false, bufferFactory, outBytes, expectedBytes, dictionary)
        CompressionAlgorithm.Raw ->
            JvmInflateStreamingDecompressor(nowrap = true, bufferFactory, outBytes, expectedBytes, dictionary)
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
 * Autobahn category-12 no-context-takeover run. GC-managed factories (Arena.ofAuto) masked it.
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
        deflater.setInputFrom(input)
        drainDeflater(onOutput)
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
        deflater.setInputFrom(input)
        drainDeflater(onOutput)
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

private class JvmInflateStreamingDecompressor(
    private val nowrap: Boolean,
    override val bufferFactory: BufferFactory,
    outputBufferSize: Int,
    expectedSize: Int,
    dictionary: ReadBuffer? = null,
) : StreamingDecompressor {
    private val inflater = Inflater(nowrap)
    private val effectiveBufferSize = if (expectedSize > 0) minOf(expectedSize, outputBufferSize) else outputBufferSize
    private val dictionaryBuffer: ByteBuffer? = bufferFactory.materializeDictionary(dictionary)
    private var currentOutput: ReadWriteBuffer? = null
    private var closed = false

    init {
        // Raw deflate has no in-band Z_NEED_DICT signal, so the dictionary must be applied
        // eagerly, before the first inflate() call. Zlib-wrapped (nowrap=false) streams
        // signal via needsDictionary() instead — applied reactively in drainInflater.
        if (nowrap) {
            dictionaryBuffer?.let { inflater.setDictionaryFrom(it) }
        }
    }

    override fun decompress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        check(!closed) { "Decompressor is closed" }
        inflater.setInputFrom(input)
        drainInflater(onOutput)
    }

    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Decompressor is closed" }
        drainInflater(onOutput)
        emitOrFreePartialBuffer(currentOutput, onOutput)
        currentOutput = null

        if (!inflater.finished() && !inflater.needsInput()) {
            throw CompressionException("Incomplete compressed data stream")
        }
    }

    override fun flush(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Decompressor is closed" }
        // Drain any remaining output the inflater can produce from previously
        // consumed input (e.g., after processing the sync marker).
        drainInflater(onOutput)
        if (emitPartialBuffer(currentOutput, onOutput)) {
            currentOutput = null
        }
    }

    override fun reset() {
        inflater.reset()
        // inflateReset does not retain a previously set dictionary; reapply for raw mode
        // immediately (see the same note in init). Zlib-wrapped mode reapplies reactively.
        if (nowrap) {
            dictionaryBuffer?.let { inflater.setDictionaryFrom(it) }
        }
        currentOutput?.freeIfNeeded()
        currentOutput = null
    }

    override fun close() {
        if (!closed) {
            inflater.end()
            currentOutput?.freeIfNeeded()
            currentOutput = null
            closed = true
        }
    }

    // Both jumps are distinct inflater states: `continue` retries after installing the dictionary
    // the inflater just asked for (that call consumed and produced nothing), `break` stops once
    // the inflater produces no output and wants no dictionary, i.e. it needs more input.
    @Suppress("LoopWithTooManyJumpStatements")
    private fun drainInflater(onOutput: (ReadBuffer) -> Unit) {
        while (!inflater.needsInput() && !inflater.finished()) {
            if (currentOutput == null) {
                currentOutput = bufferFactory.allocate(effectiveBufferSize.bytes)
            }

            val output = currentOutput!!
            val buffer = output.jvmByteBuffer()
            val count = inflater.inflateInto(buffer)

            when {
                count > 0 && buffer.remaining() == 0 -> {
                    output.resetForRead()
                    onOutput(output)
                    currentOutput = null
                }
                count == 0 -> {
                    if (inflater.needsDictionary()) {
                        val dict = dictionaryBuffer
                        if (dict != null) {
                            inflater.setDictionaryFrom(dict)
                            continue
                        }
                        throw CompressionException("Dictionary required")
                    }
                    break
                }
            }
        }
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

private class JvmGzipStreamingDecompressor(
    override val bufferFactory: BufferFactory,
    outputBufferSize: Int,
    expectedSize: Int,
) : StreamingDecompressor {
    private val inflater = Inflater(true)
    private val effectiveBufferSize = if (expectedSize > 0) minOf(expectedSize, outputBufferSize) else outputBufferSize
    private var currentOutput: ReadWriteBuffer? = null
    private var headerParsed = false
    private val headerBytes = ByteArray(12)
    private var headerPos = 0
    private var headerFlags = -1 // -1 = fixed header not yet parsed
    private var closed = false

    override fun decompress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        check(!closed) { "Decompressor is closed" }

        if (!headerParsed) {
            if (!parseGzipHeader(input)) return
            headerParsed = true
        }

        inflater.setInputFrom(input)
        drainInflater(onOutput)
    }

    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Decompressor is closed" }
        drainInflater(onOutput)
        emitOrFreePartialBuffer(currentOutput, onOutput)
        currentOutput = null
    }

    override fun reset() {
        inflater.reset()
        headerParsed = false
        headerPos = 0
        headerFlags = -1
        currentOutput?.freeIfNeeded()
        currentOutput = null
    }

    override fun close() {
        if (!closed) {
            inflater.end()
            currentOutput?.freeIfNeeded()
            currentOutput = null
            closed = true
        }
    }

    private fun drainInflater(onOutput: (ReadBuffer) -> Unit) {
        while (!inflater.needsInput() && !inflater.finished()) {
            if (currentOutput == null) {
                currentOutput = bufferFactory.allocate(effectiveBufferSize.bytes)
            }

            val output = currentOutput!!
            val buffer = output.jvmByteBuffer()
            val count = inflater.inflateInto(buffer)

            when {
                count > 0 && buffer.remaining() == 0 -> {
                    output.resetForRead()
                    onOutput(output)
                    currentOutput = null
                }
                count == 0 -> {
                    if (inflater.needsDictionary()) {
                        throw CompressionException("Dictionary required")
                    }
                    break
                }
            }
        }
    }

    private fun parseGzipHeader(buffer: ReadBuffer): Boolean {
        // Parse fixed 10-byte header if not done yet
        if (headerFlags < 0) {
            // Fast path: read all 10 bytes at once if available
            if (headerPos == 0 && buffer.remaining() >= GzipFormat.HEADER_BYTES) {
                // Read header bytes individually to avoid byte-order dependency
                for (i in 0 until GzipFormat.HEADER_BYTES) {
                    headerBytes[i] = buffer.readByte()
                }

                val magic =
                    (headerBytes[0].toInt() and 0xFF shl GzipFormat.HI_BYTE_SHIFT) or
                        (headerBytes[1].toInt() and 0xFF)
                if (magic != GzipFormat.MAGIC) {
                    throw CompressionException("Invalid gzip magic number")
                }

                headerFlags = headerBytes[GzipFormat.FLAG_BYTE_INDEX].toInt() and GzipFormat.BYTE_MASK
                headerPos = GzipFormat.HEADER_BYTES
            } else {
                // Slow path: accumulate bytes for partial headers
                while (buffer.remaining() > 0 && headerPos < GzipFormat.HEADER_BYTES) {
                    headerBytes[headerPos++] = buffer.readByte()
                }
                if (headerPos < GzipFormat.HEADER_BYTES) return false

                val magic =
                    (headerBytes[0].toInt() and 0xFF shl GzipFormat.HI_BYTE_SHIFT) or
                        (headerBytes[1].toInt() and 0xFF)
                if (magic != GzipFormat.MAGIC) {
                    throw CompressionException("Invalid gzip magic number")
                }

                headerFlags = headerBytes[GzipFormat.FLAG_BYTE_INDEX].toInt() and GzipFormat.BYTE_MASK
            }
        }

        return parseOptionalGzipFields(buffer, headerFlags)
    }

    private fun parseOptionalGzipFields(
        buffer: ReadBuffer,
        flags: Int,
    ): Boolean {
        // FEXTRA: 2-byte length + extra data
        if ((flags and GzipFormat.FLAG_FEXTRA) != 0) {
            while (buffer.remaining() > 0 && headerPos < GzipFormat.FEXTRA_LENGTH_END) {
                headerBytes[headerPos++] = buffer.readByte()
            }
            if (headerPos < GzipFormat.FEXTRA_LENGTH_END) return false

            val xlen =
                (headerBytes[GzipFormat.HEADER_BYTES].toInt() and 0xFF) or
                    ((headerBytes[GzipFormat.HEADER_BYTES + 1].toInt() and 0xFF) shl GzipFormat.HI_BYTE_SHIFT)
            repeat(xlen) {
                if (buffer.remaining() == 0) return false
                buffer.readByte()
            }
        }

        // FNAME: null-terminated string
        if ((flags and GzipFormat.FLAG_FNAME) != 0) {
            while (buffer.remaining() > 0) {
                if (buffer.readByte() == 0.toByte()) break
            }
        }

        // FCOMMENT: null-terminated string
        if ((flags and GzipFormat.FLAG_FCOMMENT) != 0) {
            while (buffer.remaining() > 0) {
                if (buffer.readByte() == 0.toByte()) break
            }
        }

        // FHCRC: 2-byte CRC16
        if ((flags and GzipFormat.FLAG_FHCRC) != 0) {
            if (buffer.remaining() < 2) return false
            buffer.readShort()
        }

        return true
    }
}
