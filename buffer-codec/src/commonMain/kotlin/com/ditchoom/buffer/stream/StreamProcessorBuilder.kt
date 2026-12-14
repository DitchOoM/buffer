package com.ditchoom.buffer.stream

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.pool.BufferPool

/**
 * Builder for creating StreamProcessors with composable transforms.
 *
 * External modules add extension functions to this builder to provide transforms:
 * ```kotlin
 * // In buffer-compression module
 * fun StreamProcessorBuilder.decompress(
 *     algorithm: CompressionAlgorithm = CompressionAlgorithm.Gzip
 * ): StreamProcessorBuilder = transform(StreamTransform.decompression(algorithm))
 * ```
 *
 * Usage:
 * ```kotlin
 * // Sync processor (throws on JS for async-only transforms)
 * val processor = StreamProcessor.builder(pool)
 *     .decompress(Gzip)
 *     .build()
 *
 * // Async processor (works everywhere)
 * val suspendingProcessor = StreamProcessor.builder(pool)
 *     .decompress(Gzip)
 *     .buildSuspending()
 * ```
 */
class StreamProcessorBuilder(
    val pool: BufferPool,
    val byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
) {
    private var transform: StreamTransform = StreamTransform.None

    /**
     * Adds a transform to the pipeline. What is appended goes through the transforms in the order they were added
     * (`transform(a).transform(b)` is `a then b`), and the processor holds what the last one emits.
     *
     * @return this builder for chaining
     */
    fun transform(next: StreamTransform): StreamProcessorBuilder {
        transform = transform then next
        return this
    }

    /**
     * Builds a synchronous StreamProcessor with all transforms applied.
     *
     * @throws UnsupportedOperationException if any transform is async-only
     */
    fun build(): StreamProcessor = StreamProcessor.create(pool, byteOrder, transform)

    /**
     * Builds a suspending StreamProcessor with all transforms applied.
     * This always works, even with async-only transforms like JS CompressionStream.
     */
    fun buildSuspending(): SuspendingStreamProcessor = SyncToSuspendingProcessor(StreamProcessor.create(pool, byteOrder), transform)

    /**
     * Builds a suspending StreamProcessor that auto-fills from the given callback.
     *
     * Read and peek operations automatically invoke [refill] when the processor
     * doesn't have enough data, eliminating manual `ensureAvailable` loops.
     *
     * The [refill] callback must call [AutoFillingSuspendingStreamProcessor.append]
     * with new data, or throw [EndOfStreamException] if the data source is exhausted.
     *
     * ```kotlin
     * val processor = StreamProcessor.builder(pool)
     *     .buildSuspendingWithAutoFill { stream ->
     *         val buffer = pool.acquire(bufferSize)
     *         val bytesRead = socket.read(buffer, timeout)
     *         if (bytesRead <= 0) throw EndOfStreamException()
     *         buffer.setLimit(buffer.position())
     *         buffer.position(0)
     *         stream.append(buffer)
     *     }
     * ```
     *
     * ktlint (no .editorconfig) collapses this signature onto one line, so it cannot be wrapped.
     */
    @Suppress("MaxLineLength")
    fun buildSuspendingWithAutoFill(refill: suspend (AutoFillingSuspendingStreamProcessor) -> Unit): AutoFillingSuspendingStreamProcessor {
        val delegate = buildSuspending()
        return AutoFillingSuspendingStreamProcessor(delegate, refill)
    }
}

/**
 * Creates a StreamProcessorBuilder for composing transforms.
 */
fun StreamProcessor.Companion.builder(
    pool: BufferPool,
    byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): StreamProcessorBuilder = StreamProcessorBuilder(pool, byteOrder)
