package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer

/** Where an inflater stands once it has read everything it was given: the platform's answer, judged by [StreamEnd]. */
internal sealed interface InflaterStand {
    /** The format's own end was read (its checksum too, where it has one), and [unread] of the given bytes lie behind it. */
    class AtEnd(
        val unread: Long,
    ) : InflaterStand

    /** The closing bytes that were asked for, and nothing else, led to the end: they gave no output. */
    data object AtFlush : InflaterStand

    /** Neither: the stream goes on. */
    data object Midway : InflaterStand
}

/**
 * The one place that says whether a compressed stream may be called whole. An end that was not seen is a [CompressionException], on every
 * platform and in every form of the API:
 *
 * - **Gzip and zlib** end with their checksum (gzip: after the last member). Nothing may follow.
 * - **Raw deflate** ends with its final block, or where its writer flushed: permessage-deflate (RFC 7692) sends messages that have no final
 *   block, with the marker `00 00 FF FF` cut off. At such a point, and at no other, a final empty block can follow and gives no output, so
 *   that is what is asked. The marker alone is an empty message. The flush block may also stand behind the final block (RFC 7692
 *   section 7.2.3.4). Raw deflate has no checksum and no length: a stream cut exactly where its writer flushed is a whole stream.
 */
internal class StreamEnd(
    private val algorithm: CompressionAlgorithm,
) {
    private var given = 0L

    /** The last eight bytes given, the newest lowest. */
    private var tail = 0L

    /** Counts the unread bytes of [input], which the inflater is given next. */
    fun give(input: ReadBuffer) {
        val size = input.remaining()
        val end = input.limit()
        // per-byte: the last eight bytes at most
        for (at in end - minOf(size, Long.SIZE_BYTES) until end) tail = (tail shl Byte.SIZE_BITS) or (input.get(at).toLong() and BYTE)
        given += size
    }

    /** How many bytes were given since the last [reset]. */
    val total: Long get() = given

    fun reset() {
        given = 0L
        tail = 0L
    }

    /**
     * Throws unless the stream ends here. [stand] says where the inflater stands; when it is midway, it is first given the bytes passed to
     * it (none for a format whose end is always marked) and says what they led to.
     */
    fun require(stand: (closing: ByteArray) -> InflaterStand) {
        requireAny()
        if (isBareMarker()) return
        when (val at = stand(closing())) {
            is InflaterStand.AtEnd ->
                if (at.unread != 0L && !isFlushBlock(at.unread)) {
                    throw CompressionException("${at.unread} bytes follow the end of the compressed data")
                }
            InflaterStand.AtFlush -> Unit
            InflaterStand.Midway -> throw CompressionException("Incomplete compressed data: it ends after $given bytes, in the middle")
        }
    }

    /** Throws when no byte was given: no format has an empty stream. */
    fun requireAny() {
        if (given == 0L) throw CompressionException("Incomplete compressed data: there is none")
    }

    /** The marker and nothing before it: a flushed stream of no bytes, from a writer that also cut off the block's header. */
    private fun isBareMarker(): Boolean =
        algorithm == CompressionAlgorithm.Raw && given == DeflateFormat.SYNC_FLUSH_MARKER_BYTES.toLong() && tail == MARKER

    private fun closing(): ByteArray =
        when {
            algorithm != CompressionAlgorithm.Raw -> NOTHING
            given >= DeflateFormat.SYNC_FLUSH_MARKER_BYTES && tail and MARKER_MASK == MARKER -> FINAL_BLOCK
            else -> MARKER_AND_FINAL_BLOCK
        }

    /** The [unread] bytes behind a final block are an empty stored block, whole or as far as one that was cut off or never sent. */
    private fun isFlushBlock(unread: Long): Boolean =
        algorithm == CompressionAlgorithm.Raw &&
            when (unread) {
                HEADER_ONLY -> tail and BYTE == 0L
                MARKER_ONLY -> tail and MARKER_MASK == MARKER
                WHOLE_BLOCK -> tail and WHOLE_BLOCK_MASK == MARKER
                else -> false
            }

    private companion object {
        const val BYTE = 0xFFL
        const val MARKER = 0x0000FFFFL
        const val MARKER_MASK = 0xFFFFFFFFL
        const val WHOLE_BLOCK_MASK = 0xFFFFFFFFFFL
        const val HEADER_ONLY = 1L
        const val MARKER_ONLY = 4L
        const val WHOLE_BLOCK = 5L

        val NOTHING = ByteArray(0)
        val FINAL_BLOCK = byteArrayOf(1, 0, 0, -1, -1)
        val MARKER_AND_FINAL_BLOCK = byteArrayOf(0, 0, -1, -1) + FINAL_BLOCK
    }
}

/**
 * The life of every decompressor, suspending or not: it takes input until its end was found, or until something threw. A call that threw may
 * have given the inflater a part of its input, or the bytes that ask for the end, so nothing is taken after it until [restart].
 */
internal class DecompressorLife(
    algorithm: CompressionAlgorithm,
) {
    internal sealed interface Phase {
        data object Open : Phase

        data object Finished : Phase

        data object Closed : Phase

        class Failed(
            val cause: Throwable,
        ) : Phase
    }

    internal var phase: Phase = Phase.Open
    val end = StreamEnd(algorithm)

    /** Gives [input] to [inflate], to its last byte: what lies behind the end of the stream is counted and refused by [finish]. */
    inline fun take(
        input: ReadBuffer,
        inflate: () -> Unit,
    ) {
        requireWhole()
        check(phase == Phase.Open) { "Decompressor is finished: reset() starts the next stream" }
        if (!input.hasRemaining()) return
        end.give(input)
        failing(inflate)
        input.position(input.limit())
    }

    /** Runs [drain], or gives [nothing] behind the end. */
    inline fun <T> flush(
        nothing: T,
        drain: () -> T,
    ): T {
        requireWhole()
        return if (phase == Phase.Finished) nothing else failing(drain)
    }

    /** Runs [end], which throws unless the stream ends here; a second call gives [nothing]. */
    inline fun <T> finish(
        nothing: T,
        end: () -> T,
    ): T {
        requireWhole()
        if (phase == Phase.Finished) return nothing
        val rest = failing(end)
        if (phase == Phase.Open) phase = Phase.Finished
        return rest
    }

    inline fun restart(restart: () -> Unit) {
        if (phase == Phase.Closed) return
        end.reset()
        failing(restart)
        phase = Phase.Open
    }

    inline fun close(free: () -> Unit) {
        if (phase == Phase.Closed) return
        phase = Phase.Closed
        free()
    }

    fun requireWhole() {
        check(phase != Phase.Closed) { "Decompressor is closed" }
        val failed = phase as? Phase.Failed ?: return
        throw CompressionException("The stream failed before this: reset() starts the next one", failed.cause)
    }

    /** Whatever [call] throws, also a caller's `onOutput` or a cancellation, left the input half read. */
    @Suppress("TooGenericExceptionCaught") // rethrown
    inline fun <T> failing(call: () -> T): T =
        try {
            call()
        } catch (e: Throwable) {
            if (phase != Phase.Closed) phase = Phase.Failed(e)
            throw e
        }
}

/**
 * A streaming decompressor whose life and whose end are the same on every platform; a subclass is the platform's inflater. The subclass
 * cannot leave the end unchecked: [finish] is final and asks it where it [stands].
 */
internal abstract class EndCheckedDecompressor(
    algorithm: CompressionAlgorithm,
    final override val bufferFactory: BufferFactory,
) : StreamingDecompressor {
    private val life = DecompressorLife(algorithm)

    /** Inflates what [input] holds, or keeps it for [drain]. */
    protected abstract fun inflate(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    )

    /** Passes on all output of what was given so far. */
    protected abstract fun drain(onOutput: (ReadBuffer) -> Unit)

    /** Where the inflater stands after [drain]; when midway, after it was given [closing] as well (see [StreamEnd.require]). */
    protected abstract fun stands(closing: ByteArray): InflaterStand

    protected abstract fun restart()

    protected abstract fun free()

    final override fun decompress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) = life.take(input) { inflate(input, onOutput) }

    final override fun flush(onOutput: (ReadBuffer) -> Unit) = life.flush(Unit) { drain(onOutput) }

    final override fun finish(onOutput: (ReadBuffer) -> Unit) =
        life.finish(Unit) {
            drain(onOutput)
            life.end.require(::stands)
        }

    final override fun reset() = life.restart(::restart)

    final override fun close() = life.close(::free)
}
