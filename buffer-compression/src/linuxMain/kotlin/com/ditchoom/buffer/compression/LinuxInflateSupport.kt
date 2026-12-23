package com.ditchoom.buffer.compression

import com.ditchoom.buffer.ReadBuffer
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UByteVar
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawPtr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import platform.zlib.Z_NEED_DICT
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.Z_SYNC_FLUSH
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.inflateReset
import platform.zlib.z_stream

// Shared setup/refusal steps for the zlib inflate drivers in LinuxCompression.kt (one-shot) and
// LinuxStreamingCompression.kt (streaming). Kept out of the inflate loops themselves: the loops are
// the zlib state machine and are best read as such, while these steps are straight-line
// initialisation and error mapping that would otherwise be copy-pasted at four call sites.

/**
 * Handles zlib's `Z_NEED_DICT` for the streaming inflate drivers: install [dictionary], or map the
 * two possible refusals — none supplied, or one zlib rejects (wrong Adler-32) — onto a typed
 * [CompressionException]. Shared by every `Z_NEED_DICT` branch so the mapping cannot drift.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun applyDictionaryOrThrow(
    stream: CPointer<z_stream>,
    dictionary: ReadBuffer?,
) {
    val dict = dictionary ?: throw CompressionException("Dictionary required")
    val setResult = applyInflateDictionary(stream, dict)
    if (setResult != Z_OK) {
        throw CompressionException("inflateSetDictionary failed with code: $setResult")
    }
}

/**
 * Initialises [stream] for inflate: clear the allocator hooks, pick window bits for [algorithm],
 * and eagerly install [dictionary] for raw deflate. Raw streams carry no in-band `Z_NEED_DICT`
 * signal, so the dictionary must be set up front; zlib-wrapped streams signal reactively from the
 * inflate loop instead.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun initInflateStream(
    stream: z_stream,
    algorithm: CompressionAlgorithm,
    dictionary: ReadBuffer?,
) {
    stream.zalloc = null
    stream.zfree = null
    stream.opaque = null

    val result = inflateInit2(stream.ptr, resolveWindowBits(algorithm, WindowBits.Default))
    if (result != Z_OK) {
        throw CompressionException("inflateInit2 failed with code: $result")
    }

    if (algorithm == CompressionAlgorithm.Raw) {
        dictionary?.let { applyInflateDictionary(stream.ptr, it) }
    }
}

/** A z_stream of its own, ready for the first byte; give it back with [closeInflateStream]. */
@OptIn(ExperimentalForeignApi::class)
internal fun openInflateStream(
    algorithm: CompressionAlgorithm,
    dictionary: ReadBuffer?,
): CPointer<z_stream> {
    val stream = nativeHeap.alloc<z_stream>()
    stream.next_in = null
    stream.avail_in = 0u
    stream.next_out = null
    stream.avail_out = 0u
    try {
        initInflateStream(stream, algorithm, dictionary)
    } catch (refused: CompressionException) {
        nativeHeap.free(stream.rawPtr)
        throw refused
    }
    return stream.ptr
}

@OptIn(ExperimentalForeignApi::class)
internal fun closeInflateStream(stream: CPointer<z_stream>) {
    inflateEnd(stream)
    nativeHeap.free(stream.pointed.rawPtr)
}

/** Makes [stream] ready for the next stream. zlib forgets the dictionary, so raw deflate is given it again (see [initInflateStream]). */
@OptIn(ExperimentalForeignApi::class)
internal fun restartInflateStream(
    stream: CPointer<z_stream>,
    algorithm: CompressionAlgorithm,
    dictionary: ReadBuffer?,
) {
    resetInflate(stream)
    if (algorithm == CompressionAlgorithm.Raw) dictionary?.let { applyInflateDictionary(stream, it) }
}

@OptIn(ExperimentalForeignApi::class)
private fun resetInflate(stream: CPointer<z_stream>) {
    val result = inflateReset(stream)
    if (result != Z_OK) throw CompressionException("inflateReset failed with code: $result")
}

/** Whether there is something to inflate: before the end, or when another gzip member follows it, which is started here. */
@OptIn(ExperimentalForeignApi::class)
internal fun goesOn(
    stream: CPointer<z_stream>,
    algorithm: CompressionAlgorithm,
    ended: Boolean,
): Boolean {
    if (!ended) return true
    if (algorithm != CompressionAlgorithm.Gzip || stream.pointed.avail_in == 0u) return false
    resetInflate(stream)
    return true
}

/** One `inflate()` into the output [stream] points to; whether it reached the end. No progress is no error: input or room ran out. */
@OptIn(ExperimentalForeignApi::class)
internal fun inflateStep(
    stream: CPointer<z_stream>,
    dictionary: ReadBuffer?,
    flush: Int = Z_SYNC_FLUSH,
): Boolean =
    when (val result = inflate(stream, flush)) {
        Z_STREAM_END -> true
        Z_OK, NO_PROGRESS -> false
        Z_NEED_DICT -> {
            applyDictionaryOrThrow(stream, dictionary)
            false
        }
        else -> throw CompressionException("Corrupt compressed data: inflate failed with code $result")
    }

/** The answer [StreamEnd.require] asks for. */
@OptIn(ExperimentalForeignApi::class)
internal fun inflaterStand(
    stream: CPointer<z_stream>,
    ended: Boolean,
    unread: Long,
    closing: ByteArray,
): InflaterStand =
    when {
        ended -> InflaterStand.AtEnd(unread)
        closing.isNotEmpty() && endsWith(stream, closing) -> InflaterStand.AtFlush
        else -> InflaterStand.Midway
    }

/** Whether [closing] leads to the end, with no output on the way and no byte left over. */
@OptIn(ExperimentalForeignApi::class)
private fun endsWith(
    stream: CPointer<z_stream>,
    closing: ByteArray,
): Boolean =
    memScoped {
        val room = alloc<UByteVar>()
        closing.usePinned { pinned ->
            stream.pointed.next_in = pinned.addressOf(0).reinterpret()
            stream.pointed.avail_in = closing.size.convert()
            stream.pointed.next_out = room.ptr
            stream.pointed.avail_out = 1u
            val result = inflate(stream, Z_SYNC_FLUSH)
            val all = stream.pointed.avail_in == 0u && stream.pointed.avail_out == 1u
            stream.pointed.avail_in = 0u
            result == Z_STREAM_END && all
        }
    }

/** `Z_BUF_ERROR`. */
private const val NO_PROGRESS = -5
