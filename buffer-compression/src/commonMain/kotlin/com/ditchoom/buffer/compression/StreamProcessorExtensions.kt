package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.stream.SegmentSink
import com.ditchoom.buffer.stream.StreamProcessorBuilder
import com.ditchoom.buffer.stream.StreamTransform
import com.ditchoom.buffer.stream.SuspendingSegmentSink
import com.ditchoom.buffer.stream.append

/**
 * Adds decompression to the StreamProcessor pipeline.
 *
 * Usage:
 * ```kotlin
 * val processor = StreamProcessor.builder(pool)
 *     .decompress(CompressionAlgorithm.Gzip)
 *     .build()
 *
 * processor.append(compressedChunk1)
 * processor.append(compressedChunk2)
 * processor.finish()
 * processor.readBufferScoped(processor.available()) { handle(this) }
 * ```
 *
 * @param algorithm The compression algorithm to decompress (default: Gzip)
 * @param bufferFactory Buffer factory (default: the builder's pool, which itself is a [BufferFactory])
 */
fun StreamProcessorBuilder.decompress(
    algorithm: CompressionAlgorithm = CompressionAlgorithm.Gzip,
    bufferFactory: BufferFactory = pool,
): StreamProcessorBuilder = transform(StreamTransform.decompression(algorithm, bufferFactory))

/**
 * The transform that decompresses what is appended: each run is decompressed where it lies (nothing is copied before
 * the decompressor) and the plain bytes go on to the next stage. Compose it: `StreamTransform.observing { crc(it) } then
 * StreamTransform.decompression(Gzip)` checks the compressed bytes, then decompresses them.
 *
 * ```kotlin
 * val stream = StreamProcessor.create(pool, transform = StreamTransform.decompression(CompressionAlgorithm.Gzip))
 * stream.append(compressedChunk)      // a ReadBuffer
 * stream.append(compressedSegments)   // owned ByteSegments
 * stream.finish()                     // passes on the rest, and throws when the compressed data is not whole
 * stream.readBufferScoped(stream.available()) { handle(this) }
 * stream.release()                    // frees; it checks nothing, so finish() comes first
 * ```
 */
fun StreamTransform.Companion.decompression(
    algorithm: CompressionAlgorithm = CompressionAlgorithm.Gzip,
    bufferFactory: BufferFactory = BufferFactory.Default,
): StreamTransform = DecompressionTransform(algorithm, bufferFactory)

private class DecompressionTransform(
    private val algorithm: CompressionAlgorithm,
    private val bufferFactory: BufferFactory,
) : StreamTransform {
    override fun applyTo(downstream: SegmentSink): SegmentSink = DecompressingSink(downstream, algorithm, bufferFactory)

    override fun applyTo(downstream: SuspendingSegmentSink): SuspendingSegmentSink =
        SuspendingDecompressingSink(downstream, algorithm, bufferFactory)
}

/** The stage of [DecompressionTransform]: decompresses each run of what is appended, and gives the run back. */
@OptIn(InternalBufferApi::class)
private class DecompressingSink(
    private val downstream: SegmentSink,
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
) : SegmentSink {
    private val decompressor =
        StreamingDecompressor.create(
            algorithm = algorithm,
            bufferFactory = bufferFactory,
        )
    private var ingress = Ingress.Open

    // Made once: a lambda built per append would be allocated whenever the JIT does not inline it away.
    private val emit: (ReadBuffer) -> Unit = { decompressedChunk -> downstream.append(decompressedChunk) }

    override fun append(segments: ByteSegments) {
        require(ingress == Ingress.Open) { "Cannot append after finish()" }
        val owned = segments.giveAway()
        try {
            owned.forEachRun { run -> decompressor.decompress(run, emit) }
        } finally {
            owned.close()
        }
    }

    override fun finish() {
        decompressor.finish(emit)
        ingress = Ingress.Finished
        downstream.finish()
    }

    /** Frees, and checks nothing: whether the compressed data was whole is what [finish] says. */
    override fun release() {
        try {
            decompressor.close()
        } finally {
            downstream.release()
        }
    }
}

/** Whether a stage takes more. One that failed takes none either: its decompressor refuses it. */
private enum class Ingress { Open, Finished }

/** The suspending stage of [DecompressionTransform]; works on every platform, including browser JavaScript. */
@OptIn(InternalBufferApi::class)
private class SuspendingDecompressingSink(
    private val downstream: SuspendingSegmentSink,
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
) : SuspendingSegmentSink {
    private val decompressor =
        SuspendingStreamingDecompressor.create(
            algorithm = algorithm,
            bufferFactory = bufferFactory,
        )
    private var ingress = Ingress.Open

    override suspend fun append(segments: ByteSegments) {
        require(ingress == Ingress.Open) { "Cannot append after finish()" }
        val owned = segments.giveAway()
        try {
            owned.forEachRun { run -> decompressor.decompress(run).passTo { downstream.append(it) } }
        } finally {
            owned.close()
        }
    }

    override suspend fun finish() {
        decompressor.finish().passTo { downstream.append(it) }
        ingress = Ingress.Finished
        downstream.finish()
    }

    override fun release() {
        try {
            decompressor.close()
        } finally {
            downstream.release()
        }
    }
}
