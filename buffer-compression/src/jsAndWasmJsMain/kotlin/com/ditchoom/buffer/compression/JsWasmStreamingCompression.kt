package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.writeBytes

// Shared JS/wasmJs streaming compression factories and implementations.
// All JS interop is delegated to JsByteArray and the expect functions in JsInterop.kt.

// ============================================================================
// Factory functions (actual declarations for commonMain expects)
// ============================================================================

actual fun StreamingCompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    bufferFactory: BufferFactory,
    outputBufferSize: ByteCount,
    windowBits: WindowBits,
    dictionary: ReadBuffer?,
): StreamingCompressor {
    requireDictionarySupport(algorithm, dictionary)
    return if (isNodeJs) {
        JsNodeStreamingCompressor(algorithm, level, bufferFactory, windowBits, dictionary?.copyToJsByteArray())
    } else {
        throw UnsupportedOperationException(
            "Synchronous streaming compression not supported in browser. " +
                "Use SuspendingStreamingCompressor.create() instead.",
        )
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
    return if (isNodeJs) {
        JsNodeStreamingDecompressor(algorithm, bufferFactory, dictionary?.copyToJsByteArray())
    } else {
        throw UnsupportedOperationException(
            "Synchronous streaming decompression not supported in browser. " +
                "Use SuspendingStreamingDecompressor.create() instead.",
        )
    }
}

actual fun SuspendingStreamingCompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    bufferFactory: BufferFactory,
    dictionary: ReadBuffer?,
): SuspendingStreamingCompressor {
    requireDictionarySupport(algorithm, dictionary)
    return if (isNodeJs) {
        NodeTransformStreamingCompressor(algorithm, level, bufferFactory, dictionary?.copyToJsByteArray())
    } else {
        BrowserStreamingCompressor(algorithm, bufferFactory)
    }
}

actual fun SuspendingStreamingDecompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    dictionary: ReadBuffer?,
): SuspendingStreamingDecompressor {
    requireDictionarySupport(algorithm, dictionary)
    return if (isNodeJs) {
        NodeTransformStreamingDecompressor(algorithm, bufferFactory, dictionary?.copyToJsByteArray())
    } else {
        BrowserStreamingDecompressor(algorithm, bufferFactory)
    }
}

// ============================================================================
// Node.js sync streaming (accumulate chunks, compress on flush/finish)
// ============================================================================

/**
 * Stateful sync compressor backed by a persistent Node.js zlib Transform stream.
 *
 * Uses the C++ handle's `writeSync()` directly (via [processSync]) for [flush] so the
 * LZ77 sliding window is preserved across calls — required for WebSocket
 * permessage-deflate with `client_no_context_takeover` disabled. [finish] takes the
 * destroy-on-completion path via [processSyncOneShot], matching the old one-shot
 * `deflateSync` behavior.
 *
 * State machine:
 * - Created: `stream` non-null; compress/flush/finish all valid.
 * - After [finish]: `stream` is null (handle destroyed inside `_processChunk`); only
 *   [reset] or [close] are valid.
 * - After [reset]: fresh stream; back to Created.
 * - After [close]: terminal; all operations throw.
 */
private class JsNodeStreamingCompressor(
    private val algorithm: CompressionAlgorithm,
    private val level: CompressionLevel,
    override val bufferFactory: BufferFactory,
    private val customWindowBits: WindowBits,
    private val dictionary: JsByteArray? = null,
) : StreamingCompressor {
    private var stream: NodeTransformHandle? = createCompressStream(algorithm, level, customWindowBits, dictionary)
    private val accumulatedChunks = mutableListOf<JsByteArray>()
    private var totalBytes = 0
    private var closed = false

    /** A zlib error destroyed [s]: drop it, so [reset] makes a fresh stream rather than resetting a closed handle. */
    private inline fun <T> failClosed(
        s: NodeTransformHandle,
        block: () -> T,
    ): T =
        try {
            zlibCall(block)
        } catch (e: CompressionException) {
            stream = null
            s.destroy()
            throw e
        }

    override fun compress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        check(!closed) { "Compressor is closed" }
        val remaining = input.remaining()
        if (remaining > 0) {
            accumulatedChunks.add(input.copyToJsByteArray())
            totalBytes += remaining
        }
    }

    override fun flush(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        val s = stream ?: return
        val input = if (totalBytes == 0) emptyJsByteArray() else combineJsByteArrays(accumulatedChunks, totalBytes)
        accumulatedChunks.clear()
        totalBytes = 0
        val result = failClosed(s) { s.processSync(input, zlibSyncFlushFlag()) }
        if (result.byteLength() > 0) {
            onOutput(result.toPlatformBuffer(bufferFactory))
        }
    }

    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        val s = stream ?: return
        val input = if (totalBytes == 0) emptyJsByteArray() else combineJsByteArrays(accumulatedChunks, totalBytes)
        accumulatedChunks.clear()
        totalBytes = 0
        stream = null
        val result = zlibCall { s.processSyncOneShot(input, zlibFinishFlag()) }
        if (result.byteLength() > 0) {
            onOutput(result.toPlatformBuffer(bufferFactory))
        }
    }

    override fun reset() {
        accumulatedChunks.clear()
        totalBytes = 0
        // In-place handle reset (deflateReset) avoids destroying and reallocating the
        // C++ zlib handle on every message — critical under `no_context_takeover`
        // where the websocket layer calls reset() per message. Only allocate a fresh
        // stream if `finish()` already destroyed it (`stream == null`), OR if a
        // dictionary is set: Node's `stream.reset()` (deflateReset) does not retain a
        // previously configured dictionary, unlike a fresh createCompressStream() call.
        val s = stream
        if (s != null && dictionary == null) {
            s.resetState()
        } else {
            s?.destroy()
            stream = createCompressStream(algorithm, level, customWindowBits, dictionary)
        }
    }

    override fun close() {
        if (!closed) {
            stream?.destroy()
            stream = null
            accumulatedChunks.clear()
            closed = true
        }
    }
}

/**
 * A Node.js zlib inflater that lives as long as one compressed stream, with what the stream's end is judged by: how much of what it was
 * given it did not read.
 *
 * Node does not say that zlib met the end; it says how many bytes zlib took. So the end is asked for with one more byte, a zero: an
 * inflater at its end does not take it (Node's gunzip starts another member only at a byte that is not zero).
 */
private class NodeInflater(
    private val algorithm: CompressionAlgorithm,
    private val dictionary: JsByteArray?,
) {
    private var stream: NodeTransformHandle? = createDecompressStream(algorithm, dictionary = dictionary)
    private val pending = mutableListOf<JsByteArray>()
    private var pendingBytes = 0

    /** Bytes that were given after the end. */
    private var unread = 0L

    /** Keeps the unread bytes of [input] for the next [drain]. */
    fun keep(input: ReadBuffer) {
        pendingBytes += input.remaining()
        pending.add(input.copyToJsByteArray())
    }

    fun drain(): List<JsByteArray> = drainBy { handle, input -> listOf(handle.processSync(input, zlibSyncFlushFlag())) }

    /** [drain] on Node's zlib threads. */
    suspend fun drainSuspending(): List<JsByteArray> = drainBy { handle, input -> handle.writeAndFlush(listOf(input)) }

    private inline fun drainBy(write: (NodeTransformHandle, JsByteArray) -> List<JsByteArray>): List<JsByteArray> {
        val size = pendingBytes
        if (size == 0) return emptyList()
        val input = combineJsByteArrays(pending, size)
        pending.clear()
        pendingBytes = 0
        if (unread > 0) {
            unread += size
            return emptyList()
        }
        val handle = stream ?: throw CompressionException("The compressed data was corrupt before this: reset() starts the next stream")
        val before = handle.bytesConsumed()
        val output = closingOnFailure(handle) { write(handle, input) }
        unread = size - (handle.bytesConsumed() - before)
        return output.filter { it.byteLength() > 0 }
    }

    /** A zlib error destroyed [handle]: drop it, so that [restart] makes a fresh one rather than resetting a closed one. */
    private inline fun <T> closingOnFailure(
        handle: NodeTransformHandle,
        block: () -> T,
    ): T =
        try {
            zlibCall(block)
        } catch (e: CompressionException) {
            stream = null
            handle.destroy()
            throw e
        }

    fun stands(closing: ByteArray): InflaterStand {
        if (unread > 0) return InflaterStand.AtEnd(unread)
        val handle = stream ?: return InflaterStand.Midway
        val asked = closing.size + 1
        val before = handle.bytesConsumed()
        val output =
            try {
                closingOnFailure(handle) { handle.processSync((closing + 0).copyToJsByteArray(), zlibSyncFlushFlag()) }
            } catch (_: CompressionException) {
                return InflaterStand.Midway
            }
        return when (asked - (handle.bytesConsumed() - before)) {
            asked.toLong() -> InflaterStand.AtEnd(0L)
            1L -> if (output.byteLength() == 0) InflaterStand.AtFlush else InflaterStand.Midway
            else -> InflaterStand.Midway
        }
    }

    private fun ByteArray.copyToJsByteArray(): JsByteArray {
        val buffer = BufferFactory.Default.allocate(size.bytes)
        try {
            buffer.writeBytes(this)
            buffer.resetForRead()
            return buffer.copyToJsByteArray()
        } finally {
            buffer.freeNativeMemory()
        }
    }

    /**
     * Ready for the next stream. An in-place reset (inflateReset) is much cheaper than a new stream, which matters when every message is a
     * stream of its own; [inPlace] is false after [drainSuspending], whose stream may have ended. `stream.reset()` forgets a dictionary.
     */
    fun restart(inPlace: Boolean) {
        pending.clear()
        pendingBytes = 0
        unread = 0L
        val handle = stream
        if (handle != null && inPlace && dictionary == null) {
            handle.resetState()
        } else {
            handle?.destroy()
            stream = createDecompressStream(algorithm, dictionary = dictionary)
        }
    }

    fun close() {
        stream?.destroy()
        stream = null
        pending.clear()
        pendingBytes = 0
    }
}

/** Sync decompressor on a [NodeInflater]: it inflates on [flush] and [finish]. */
private class JsNodeStreamingDecompressor(
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    dictionary: JsByteArray? = null,
) : EndCheckedDecompressor(algorithm, bufferFactory) {
    private val inflater = NodeInflater(algorithm, dictionary)

    override fun inflate(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) = inflater.keep(input)

    override fun drain(onOutput: (ReadBuffer) -> Unit) = inflater.drain().forEach { onOutput(it.toPlatformBuffer(bufferFactory)) }

    override fun stands(closing: ByteArray): InflaterStand = inflater.stands(closing)

    override fun restart() = inflater.restart(inPlace = true)

    override fun free() = inflater.close()
}

// ============================================================================
// Browser CompressionStream/DecompressionStream (async)
// ============================================================================

/** Internal for its tests, as [BrowserStreamingDecompressor] is. */
internal class BrowserStreamingCompressor(
    private val algorithm: CompressionAlgorithm,
    override val bufferFactory: BufferFactory,
) : SuspendingStreamingCompressor {
    private val accumulatedChunks = mutableListOf<JsByteArray>()
    private var totalBytes = 0
    private var closed = false

    override suspend fun compress(input: ReadBuffer): List<ReadBuffer> {
        check(!closed) { "Compressor is closed" }
        val remaining = input.remaining()
        if (remaining > 0) {
            accumulatedChunks.add(input.copyToJsByteArray())
            totalBytes += remaining
        }
        return emptyList()
    }

    override suspend fun flush(): List<ReadBuffer> =
        throw UnsupportedOperationException(
            "flush() not supported in browser. Browser CompressionStream does not support flush modes.",
        )

    override suspend fun finish(): List<ReadBuffer> {
        check(!closed) { "Compressor is closed" }
        val input =
            if (totalBytes == 0) {
                emptyJsByteArray()
            } else {
                combineJsByteArrays(accumulatedChunks, totalBytes)
            }
        val compressed = zlibCall { browserCompress(input, algorithm) }
        return listOf(compressed.toPlatformBuffer(bufferFactory))
    }

    override fun reset() {
        accumulatedChunks.clear()
        totalBytes = 0
    }

    override fun close() {
        if (!closed) {
            accumulatedChunks.clear()
            closed = true
        }
    }
}

/** Internal for its tests: Node has a `DecompressionStream` too. */
internal class BrowserStreamingDecompressor(
    private val algorithm: CompressionAlgorithm,
    override val bufferFactory: BufferFactory,
) : SuspendingStreamingDecompressor {
    private val accumulatedChunks = mutableListOf<JsByteArray>()
    private var totalBytes = 0
    private val life = DecompressorLife(algorithm)

    override suspend fun decompress(input: ReadBuffer): List<ReadBuffer> {
        life.take(input) {
            totalBytes += input.remaining()
            accumulatedChunks.add(input.copyToJsByteArray())
        }
        return emptyList()
    }

    /** The whole stream is decompressed here. `DecompressionStream` itself refuses a cut stream and bytes after the end. */
    override suspend fun finish(): List<ReadBuffer> =
        life.finish(emptyList()) {
            life.end.requireAny()
            val combined = combineJsByteArrays(accumulatedChunks, totalBytes)
            forget()
            listOf(zlibCall { browserDecompress(combined, algorithm) }.toPlatformBuffer(bufferFactory))
        }

    override suspend fun flush(): List<ReadBuffer> = if (life.end.total == 0L) life.flush(emptyList()) { emptyList() } else finish()

    override fun reset() = life.restart(::forget)

    override fun close() = life.close(::forget)

    private fun forget() {
        accumulatedChunks.clear()
        totalBytes = 0
    }
}

// ============================================================================
// Node.js Transform stream (async, stateful flush)
// ============================================================================

private class NodeTransformStreamingCompressor(
    private val algorithm: CompressionAlgorithm,
    private val level: CompressionLevel,
    override val bufferFactory: BufferFactory,
    private val dictionary: JsByteArray? = null,
) : SuspendingStreamingCompressor {
    private var stream: NodeTransformHandle? = null
    private var closed = false
    private val pendingChunks = mutableListOf<JsByteArray>()

    init {
        initStream()
    }

    private fun initStream() {
        stream = createCompressStream(algorithm, level, dictionary = dictionary)
    }

    override suspend fun compress(input: ReadBuffer): List<ReadBuffer> {
        check(!closed) { "Compressor is closed" }
        if (input.remaining() == 0) return emptyList()
        pendingChunks.add(input.copyToJsByteArray())
        return emptyList()
    }

    override suspend fun flush(): List<ReadBuffer> {
        check(!closed) { "Compressor is closed" }
        val s = stream ?: return emptyList()
        val chunks = pendingChunks.toList()
        pendingChunks.clear()
        val output = zlibCall { s.writeAndFlush(chunks) }
        return output.map { it.toPlatformBuffer(bufferFactory) }
    }

    override suspend fun finish(): List<ReadBuffer> {
        check(!closed) { "Compressor is closed" }
        val s = stream ?: return emptyList()
        val chunks = pendingChunks.toList()
        pendingChunks.clear()
        stream = null
        val result = zlibCall { s.writeAndEnd(chunks) }
        return if (result.byteLength() > 0) listOf(result.toPlatformBuffer(bufferFactory)) else emptyList()
    }

    override fun reset() {
        stream?.destroy()
        pendingChunks.clear()
        initStream()
    }

    override fun close() {
        if (!closed) {
            stream?.destroy()
            stream = null
            pendingChunks.clear()
            closed = true
        }
    }
}

/** Suspending decompressor on a [NodeInflater]: it inflates on [flush] and [finish], on Node's zlib threads. */
private class NodeTransformStreamingDecompressor(
    algorithm: CompressionAlgorithm,
    override val bufferFactory: BufferFactory,
    dictionary: JsByteArray? = null,
) : SuspendingStreamingDecompressor {
    private val inflater = NodeInflater(algorithm, dictionary)
    private val life = DecompressorLife(algorithm)

    override suspend fun decompress(input: ReadBuffer): List<ReadBuffer> {
        life.take(input) { inflater.keep(input) }
        return emptyList()
    }

    override suspend fun flush(): List<ReadBuffer> = life.flush(emptyList()) { drained() }

    override suspend fun finish(): List<ReadBuffer> =
        life.finish(emptyList()) {
            collectingOutput { take ->
                drained().forEach(take)
                life.end.require(inflater::stands)
            }
        }

    private suspend fun drained(): List<ReadBuffer> = inflater.drainSuspending().map { it.toPlatformBuffer(bufferFactory) }

    override fun reset() = life.restart { inflater.restart(inPlace = false) }

    override fun close() = life.close(inflater::close)
}
