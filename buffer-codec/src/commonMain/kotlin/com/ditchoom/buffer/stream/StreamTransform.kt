package com.ditchoom.buffer.stream

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.byteSegmentsOfChunk

/**
 * Where bytes go in: the one ingress of a [StreamProcessor], and of each stage of a [StreamTransform].
 *
 * There is exactly one way in, [append] of [ByteSegments]. A plain [ReadBuffer] chunk comes in through the
 * [append] extension below, which wraps it as a one-run [ByteSegments] and calls the member: an extension cannot be
 * overridden, so a stage that overrides [append] sees every byte, whichever way the caller handed it in.
 */
interface SegmentSink {
    /**
     * Takes [segments] over: the caller's handle is dead at the call, and each run goes back to its pool once it has
     * been read past (or once [release] is called).
     */
    fun append(segments: ByteSegments)

    /**
     * Signals that all data has been appended and flushes whatever a stage buffers (a decompressor's tail). Does
     * nothing by default.
     */
    fun finish() {}

    /**
     * Frees everything held, whatever state the stage is in. It does not [finish]: a stage that has something to say about the end of its
     * input says it there, so that a `release()` in a `finally` hides no exception.
     */
    fun release()
}

/** [SegmentSink] for stages that can wait ([StreamTransform] on a platform whose transforms are async-only). */
interface SuspendingSegmentSink {
    /** As [SegmentSink.append]. */
    suspend fun append(segments: ByteSegments)

    /** As [SegmentSink.finish]. */
    suspend fun finish() {}

    /** As [SegmentSink.release]. */
    fun release()
}

/**
 * Appends one [chunk], which the sink takes over (it frees the chunk once the stream has read past it): a
 * [ByteSegments] of one run over the chunk's unread bytes `[position, limit)`, made without allocating, then the
 * sink's single ingress. An extension, so no implementer can override it and no wrapper can forward it past its logic.
 */
@OptIn(InternalBufferApi::class)
fun SegmentSink.append(chunk: ReadBuffer) {
    if (this is ChunkLane) appendChunk(chunk) else append(byteSegmentsOfChunk(chunk))
}

/**
 * A sink that holds a chunk as it is, without the handle: the same bytes the one-run [ByteSegments] of the chunk would
 * add, in the same order. Only [DefaultStreamProcessor] with nothing in front of it is one; a class that wraps a sink
 * is not, so it gets the segments and sees every byte.
 */
internal interface ChunkLane {
    fun appendChunk(chunk: ReadBuffer)
}

/** [SegmentSink.append] of one chunk, for a [SuspendingSegmentSink]. */
@OptIn(InternalBufferApi::class)
suspend fun SuspendingSegmentSink.append(chunk: ReadBuffer) = append(byteSegmentsOfChunk(chunk))

/**
 * What a [StreamProcessor] does to the bytes appended to it before it holds them: decompress, decrypt, unmask, count,
 * hash. A transform is a function from "where the output goes" to "where the input comes in", as an Okio sink
 * decorator or a Netty handler is, so it composes and holds no processor:
 *
 * ```kotlin
 * // Decompress what is appended; reads see the plain bytes.
 * val stream = StreamProcessor.builder(pool).decompress(CompressionAlgorithm.Gzip).build()
 * stream.append(compressedChunk)          // a ReadBuffer, wrapped at no cost
 * stream.append(compressedSegments)       // owned ByteSegments, run by run, in place
 * stream.finish()
 * stream.readBufferScoped(stream.available()) { handle(this) }
 *
 * // Stages run in the order written: look at the bytes, then decompress them.
 * val checked = StreamTransform.observing { run -> crc.update(run) } then DecompressionTransform(Gzip)
 * val stream2 = StreamProcessor.create(pool, transform = checked)
 *
 * // A stage of your own is a SegmentSink in front of the next one (it sees every byte: there is one ingress).
 * val unmask = StreamTransform.of { next ->
 *     object : SegmentSink {
 *         override fun append(segments: ByteSegments) { /* rewrite the runs */ next.append(segments) }
 *         override fun finish() = next.finish()
 *         override fun release() = next.release()
 *     }
 * }
 * ```
 *
 * A stage owns what it needs ([SegmentSink.release] frees it) and passes [SegmentSink.finish] and
 * [SegmentSink.release] on to the stage after it. Nothing here wraps a [StreamProcessor]: a stage is only an ingress.
 */
interface StreamTransform {
    /** The stage, for synchronous use: what this stage emits goes to [downstream]. */
    fun applyTo(downstream: SegmentSink): SegmentSink

    /**
     * The stage for a [SuspendingSegmentSink] (a suspending processor; works on every platform, including those whose
     * transforms are async-only).
     */
    fun applyTo(downstream: SuspendingSegmentSink): SuspendingSegmentSink

    /** This stage first, then [next]: `a then b` appends into `a`, whose output goes into `b`. */
    infix fun then(next: StreamTransform): StreamTransform = Composed(this, next)

    /** The transform that does nothing: its stage is [downstream] itself. */
    object None : StreamTransform {
        override fun applyTo(downstream: SegmentSink): SegmentSink = downstream

        override fun applyTo(downstream: SuspendingSegmentSink): SuspendingSegmentSink = downstream

        override fun then(next: StreamTransform): StreamTransform = next
    }

    companion object {
        /**
         * Lends each run of what is appended to [block] (read-only, valid only inside the call), then passes the
         * segments on unchanged: a checksum, a counter, a trace. An append allocates one small view per run and nothing else.
         */
        fun observing(block: (ReadBuffer) -> Unit): StreamTransform = Observing(block)

        /** A synchronous-only transform from [stage]; its suspending form is refused. */
        fun of(stage: (SegmentSink) -> SegmentSink): StreamTransform = SyncOnly(stage)
    }
}

private class Composed(
    private val first: StreamTransform,
    private val second: StreamTransform,
) : StreamTransform {
    override fun applyTo(downstream: SegmentSink): SegmentSink = first.applyTo(second.applyTo(downstream))

    override fun applyTo(downstream: SuspendingSegmentSink): SuspendingSegmentSink = first.applyTo(second.applyTo(downstream))
}

private class SyncOnly(
    private val stage: (SegmentSink) -> SegmentSink,
) : StreamTransform {
    override fun applyTo(downstream: SegmentSink): SegmentSink = stage(downstream)

    override fun applyTo(downstream: SuspendingSegmentSink): SuspendingSegmentSink =
        throw UnsupportedOperationException("a StreamTransform.of stage is synchronous: build a StreamProcessor, not a suspending one")
}

private class Observing(
    private val block: (ReadBuffer) -> Unit,
) : StreamTransform {
    override fun applyTo(downstream: SegmentSink): SegmentSink =
        object : SegmentSink {
            override fun append(segments: ByteSegments) {
                segments.forEachRun(block)
                downstream.append(segments)
            }

            override fun finish() = downstream.finish()

            override fun release() = downstream.release()
        }

    override fun applyTo(downstream: SuspendingSegmentSink): SuspendingSegmentSink =
        object : SuspendingSegmentSink {
            override suspend fun append(segments: ByteSegments) {
                segments.forEachRun(block)
                downstream.append(segments)
            }

            override suspend fun finish() = downstream.finish()

            override fun release() = downstream.release()
        }
}
