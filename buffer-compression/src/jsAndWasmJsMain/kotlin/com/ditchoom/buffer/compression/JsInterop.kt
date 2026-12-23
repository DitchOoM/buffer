package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import kotlin.coroutines.cancellation.CancellationException

// ============================================================================
// Platform detection
// ============================================================================

/** Whether running in a Node.js environment (vs browser). */
internal expect val isNodeJs: Boolean

// ============================================================================
// Opaque byte array handle — hides Int8Array (JS) vs JsAny (wasmJs)
// ============================================================================

internal expect class JsByteArray

/** Get the byte length of a [JsByteArray]. */
internal expect fun JsByteArray.byteLength(): Int

/**
 * Copies the remaining bytes of a [ReadBuffer] and consumes them. For what is kept after the call that was given the buffer: the caller may
 * overwrite or free it then, and on wasmJs its memory may grow.
 */
internal expect fun ReadBuffer.copyToJsByteArray(): JsByteArray

/**
 * Convert a [ReadBuffer] to a [JsByteArray] view, consuming remaining bytes.
 * Zero-copy on both JS (subarray) and wasmJs (view on linear memory).
 *
 * **Only safe for synchronous consumption** — on wasmJs, the view is invalidated
 * if `memory.grow()` is called (which can happen during any Kotlin allocation).
 * On both, the caller may overwrite the bytes once the call that was given the buffer returned: [copyToJsByteArray] what is kept.
 */
internal expect fun ReadBuffer.toJsByteArrayView(): JsByteArray

/** Combine multiple [JsByteArray]s into a single one; one alone is given back as it is. */
internal expect fun combineJsByteArrays(
    arrays: List<JsByteArray>,
    totalSize: Int,
): JsByteArray

/** Create an empty [JsByteArray] of size 0. */
internal expect fun emptyJsByteArray(): JsByteArray

/** Convert a [JsByteArray] to a [ReadBuffer] ready for reading (position=0, limit=length). */
internal expect fun JsByteArray.toPlatformBuffer(bufferFactory: BufferFactory = BufferFactory.Default): ReadBuffer

// ============================================================================
// Node.js sync zlib operations
// ============================================================================

/** Synchronous Node.js zlib compression. */
internal expect fun nodeZlibSync(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    windowBits: WindowBits = WindowBits.Default,
    dictionary: JsByteArray? = null,
): JsByteArray

/** Synchronous Node.js zlib compression with Z_SYNC_FLUSH. */
internal expect fun nodeZlibSyncFlush(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    windowBits: WindowBits = WindowBits.Default,
): JsByteArray

// ============================================================================
// Browser CompressionStream / DecompressionStream (async)
// ============================================================================

/** Compress via browser CompressionStream API. */
internal expect suspend fun browserCompress(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
): JsByteArray

/** Decompress via browser DecompressionStream API. */
internal expect suspend fun browserDecompress(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
): JsByteArray

// ============================================================================
// Node.js Transform stream operations (async, stateful)
// ============================================================================

/** Opaque handle to a Node.js zlib Transform stream. */
internal expect class NodeTransformHandle

/** Create a compression Transform stream. */
internal expect fun createCompressStream(
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    windowBits: WindowBits = WindowBits.Default,
    dictionary: JsByteArray? = null,
): NodeTransformHandle

/** Create a decompression Transform stream. */
internal expect fun createDecompressStream(
    algorithm: CompressionAlgorithm,
    windowBits: WindowBits = WindowBits.Default,
    dictionary: JsByteArray? = null,
): NodeTransformHandle

/**
 * Write chunks and flush with Z_SYNC_FLUSH. Returns output chunks. An inflater that met its end in the middle of a chunk ends the
 * stream there and reads no more: then this returns too, and [bytesConsumed] tells how far it came. Nothing may be written after that.
 */
internal expect suspend fun NodeTransformHandle.writeAndFlush(inputs: List<JsByteArray>): List<JsByteArray>

/** Write chunks and end the stream. Returns the combined output. */
internal expect suspend fun NodeTransformHandle.writeAndEnd(inputs: List<JsByteArray>): JsByteArray

/** Destroy the Transform stream. */
internal expect fun NodeTransformHandle.destroy()

/**
 * Reset the underlying zlib handle's internal state in place via `stream.reset()`
 * (delegates to zlib's `deflateReset` / `inflateReset` C API). Cheaper than
 * destroying and recreating the stream — no new C++ handle allocation, no JS
 * Transform-stream re-setup. Used per-message under `no_context_takeover`.
 */
internal expect fun NodeTransformHandle.resetState()

/**
 * Synchronously process [input] through a persistent Node.js zlib stream's C++ handle.
 *
 * Replicates Node's internal `processChunkSync` writeSync loop but does NOT close the
 * handle afterwards, preserving the LZ77 sliding window across calls (context takeover).
 * Pair with [zlibSyncFlushFlag] — Z_SYNC_FLUSH guarantees all output is produced once
 * input is consumed, allowing a safe loop exit before Node v24+'s Z_STREAM_END assertion.
 */
internal expect fun NodeTransformHandle.processSync(
    input: JsByteArray,
    flushFlag: Int,
): JsByteArray

/**
 * One-shot synchronous processing via Node's `_processChunk`. DESTROYS the C++ handle
 * after completing — only use for `finish()` where the stream won't be reused.
 */
internal expect fun NodeTransformHandle.processSyncOneShot(
    input: JsByteArray,
    flushFlag: Int,
): JsByteArray

/** How many bytes the stream has taken in all, by [writeAndFlush] and [processSync]; more were given when an inflater met its end. */
internal expect fun NodeTransformHandle.bytesConsumed(): Long

/** Node.js zlib `Z_SYNC_FLUSH` constant. */
internal expect fun zlibSyncFlushFlag(): Int

/** Node.js zlib `Z_FINISH` constant. */
internal expect fun zlibFinishFlag(): Int

// ============================================================================
// One-shot async Transform stream (stateless — creates and destroys stream)
// ============================================================================

/** Compress through a one-shot Transform stream. */
internal expect suspend fun nodeTransformCompressOneShot(
    inputs: List<JsByteArray>,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    dictionary: JsByteArray? = null,
): JsByteArray

/**
 * Runs one zlib call (Node's zlib, or the browser's CompressionStream) and turns its error into a
 * [CompressionException]. Both report corrupt input as a JS `Error` (thrown, or a rejected promise),
 * which crosses the interop boundary as a plain [Throwable] (see [compress]); cancellation passes
 * through.
 */
@Suppress("TooGenericExceptionCaught")
internal inline fun <T> zlibCall(block: () -> T): T =
    try {
        block()
    } catch (e: CompressionException) {
        throw e
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw CompressionException(e.message ?: "zlib failed", e)
    }
