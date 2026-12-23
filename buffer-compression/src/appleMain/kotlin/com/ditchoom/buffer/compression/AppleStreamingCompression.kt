@file:Suppress("UNCHECKED_CAST")

package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managedMemoryAccess
import com.ditchoom.buffer.nativeMemoryAccess
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.nativeHeap
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawPtr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.usePinned
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.Z_SYNC_FLUSH
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2
import platform.zlib.z_stream

/**
 * Apple streaming compressor factory using z_stream for true incremental compression.
 */
actual fun StreamingCompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    bufferFactory: BufferFactory,
    outputBufferSize: ByteCount,
    windowBits: WindowBits,
    dictionary: ReadBuffer?,
): StreamingCompressor {
    requireDictionarySupport(algorithm, dictionary)
    return AppleZlibStreamingCompressor(
        algorithm,
        level,
        bufferFactory,
        outputBufferSize.toIntOrThrow(),
        windowBits,
        bufferFactory.materializeDictionary(dictionary),
    )
}

/**
 * Apple streaming decompressor factory using z_stream for true incremental decompression.
 */
actual fun StreamingDecompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    outputBufferSize: ByteCount,
    expectedSize: ByteCount,
    dictionary: ReadBuffer?,
): StreamingDecompressor {
    requireDictionarySupport(algorithm, dictionary)
    return AppleZlibStreamingDecompressor(
        algorithm,
        bufferFactory,
        outputBufferSize.toIntOrThrow(),
        bufferFactory.materializeDictionary(dictionary),
    )
}

/**
 * Apple streaming compressor using zlib z_stream for true incremental compression.
 * Zero-copy: writes directly to output buffers via native pointers.
 * Supports all bufferFactory types including heap-allocated buffers.
 */
@OptIn(ExperimentalForeignApi::class)
private class AppleZlibStreamingCompressor(
    private val algorithm: CompressionAlgorithm,
    private val level: CompressionLevel,
    override val bufferFactory: BufferFactory,
    private val outputBufferSize: Int,
    private val customWindowBits: WindowBits,
    private val dictionary: PlatformBuffer? = null,
) : StreamingCompressor {
    private var streamPtr: CPointer<z_stream>? = null
    private var closed = false

    init {
        initStream()
    }

    private fun initStream() {
        val s = nativeHeap.alloc<z_stream>()
        s.zalloc = null
        s.zfree = null
        s.opaque = null
        s.next_in = null
        s.avail_in = 0u
        s.next_out = null
        s.avail_out = 0u

        val windowBits = resolveWindowBits(algorithm, customWindowBits)

        val result =
            deflateInit2(
                s.ptr,
                level.value,
                Z_DEFLATED,
                windowBits,
                8,
                0,
            )

        if (result != Z_OK) {
            nativeHeap.free(s.rawPtr)
            throw CompressionException("deflateInit2 failed with code: $result")
        }

        streamPtr = s.ptr
        // Must be set immediately after init/reset, before the first deflate() call.
        // deflateReset does not retain a previously set dictionary.
        dictionary?.let { applyDeflateDictionary(s.ptr, it) }
    }

    override fun compress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        check(!closed) { "Compressor is closed" }
        val s = streamPtr ?: throw CompressionException("Stream not initialized")

        val remaining = input.remaining()
        if (remaining == 0) return

        val inputPosition = input.position()

        withInputPointer(input) { inputPtr ->
            s.pointed.next_in = (inputPtr + inputPosition)?.reinterpret()
            s.pointed.avail_in = remaining.convert()

            while (s.pointed.avail_in > 0u) {
                val chunk = bufferFactory.allocate(outputBufferSize.bytes)
                withOutputPointer(chunk) { chunkPtr ->
                    s.pointed.next_out = chunkPtr.reinterpret()
                    s.pointed.avail_out = outputBufferSize.convert()

                    val result = deflate(s, Z_NO_FLUSH)
                    if (result != Z_OK && result != Z_STREAM_END) {
                        throw CompressionException("deflate failed with code: $result")
                    }

                    val produced = outputBufferSize - s.pointed.avail_out.toInt()
                    if (produced > 0) {
                        chunk.position(produced)
                        chunk.resetForRead()
                        onOutput(chunk)
                    } else {
                        chunk.freeNativeMemory()
                    }
                }
            }
        }

        input.position(inputPosition + remaining)
    }

    override fun flush(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        val s = streamPtr ?: throw CompressionException("Stream not initialized")

        s.pointed.next_in = null
        s.pointed.avail_in = 0u

        // Drain with Z_SYNC_FLUSH until no more output
        while (true) {
            val chunk = bufferFactory.allocate(outputBufferSize.bytes)
            val shouldBreak =
                withOutputPointer(chunk) { chunkPtr ->
                    s.pointed.next_out = chunkPtr.reinterpret()
                    s.pointed.avail_out = outputBufferSize.convert()

                    val result = deflate(s, Z_SYNC_FLUSH)
                    if (result != Z_OK && result != Z_STREAM_END) {
                        throw CompressionException("deflate flush failed with code: $result")
                    }

                    val produced = outputBufferSize - s.pointed.avail_out.toInt()
                    if (produced > 0) {
                        chunk.position(produced)
                        chunk.resetForRead()
                        onOutput(chunk)
                    } else {
                        chunk.freeNativeMemory()
                    }

                    // If output buffer wasn't filled, flush is complete
                    s.pointed.avail_out > 0u
                }
            if (shouldBreak) break
        }
    }

    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        val s = streamPtr ?: throw CompressionException("Stream not initialized")

        s.pointed.next_in = null
        s.pointed.avail_in = 0u

        var finished = false
        while (!finished) {
            val chunk = bufferFactory.allocate(outputBufferSize.bytes)
            withOutputPointer(chunk) { chunkPtr ->
                s.pointed.next_out = chunkPtr.reinterpret()
                s.pointed.avail_out = outputBufferSize.convert()

                val result = deflate(s, Z_FINISH)
                when (result) {
                    Z_STREAM_END -> finished = true
                    Z_OK -> {}
                    else -> throw CompressionException("deflate finish failed with code: $result")
                }

                val produced = outputBufferSize - s.pointed.avail_out.toInt()
                if (produced > 0) {
                    chunk.position(produced)
                    chunk.resetForRead()
                    onOutput(chunk)
                } else {
                    chunk.freeNativeMemory()
                }
            }
        }
    }

    override fun reset() {
        streamPtr?.let {
            deflateEnd(it)
            nativeHeap.free(it.pointed.rawPtr)
        }
        streamPtr = null
        initStream()
    }

    override fun close() {
        if (!closed) {
            streamPtr?.let {
                deflateEnd(it)
                nativeHeap.free(it.pointed.rawPtr)
            }
            streamPtr = null
            closed = true
        }
    }
}

/**
 * Apple streaming decompressor using zlib z_stream for true incremental decompression.
 * Zero-copy: writes directly to output buffers.
 */
@OptIn(ExperimentalForeignApi::class)
private class AppleZlibStreamingDecompressor(
    private val algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    private val outputBufferSize: Int,
    private val dictionary: PlatformBuffer? = null,
) : EndCheckedDecompressor(algorithm, bufferFactory) {
    private val stream: CPointer<z_stream> = openInflateStream(algorithm, dictionary)
    private var ended = false
    private var unread = 0L

    override fun inflate(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        val size = input.remaining()
        val start = input.position()
        withInputPointer(input) { inputPtr ->
            stream.pointed.next_in = (inputPtr + start)?.reinterpret()
            stream.pointed.avail_in = size.convert()
            var owing = true
            while (owing && goesOn(stream, algorithm, ended)) {
                ended = false
                val chunk = bufferFactory.allocate(outputBufferSize.bytes)
                val room =
                    try {
                        inflateInto(chunk)
                    } catch (refused: CompressionException) {
                        chunk.freeNativeMemory()
                        throw refused
                    }
                if (room < outputBufferSize) {
                    chunk.position(outputBufferSize - room)
                    chunk.resetForRead()
                    onOutput(chunk)
                } else {
                    chunk.freeNativeMemory()
                }
                // Room left: zlib took all it was given and owes no output.
                owing = room == 0 || stream.pointed.avail_in > 0u
            }
        }
        val left = stream.pointed.avail_in.toInt()
        stream.pointed.avail_in = 0u
        unread += left
        input.position(start + size - left)
    }

    /** Inflates into the empty [chunk]; the room that is left in it. */
    private fun inflateInto(chunk: ReadWriteBuffer): Int =
        withOutputPointer(chunk) { chunkPtr ->
            stream.pointed.next_out = chunkPtr.reinterpret()
            stream.pointed.avail_out = outputBufferSize.convert()
            ended = inflateStep(stream, dictionary)
            stream.pointed.avail_out.toInt()
        }

    // Output is passed on as it is made.
    override fun drain(onOutput: (ReadBuffer) -> Unit) = Unit

    override fun stands(closing: ByteArray): InflaterStand = inflaterStand(stream, ended, unread, closing)

    override fun restart() {
        ended = false
        unread = 0L
        restartInflateStream(stream, algorithm, dictionary)
    }

    override fun free() = closeInflateStream(stream)
}

/**
 * Execute a block with a pointer to the buffer's data (read path).
 * Handles PooledBuffer unwrapping and ByteArrayBuffer pinning.
 */
@OptIn(ExperimentalForeignApi::class)
private inline fun <R> withInputPointer(
    buffer: ReadBuffer,
    block: (CPointer<ByteVar>) -> R,
): R {
    val nativeAccess = buffer.nativeMemoryAccess
    if (nativeAccess != null) {
        return block(nativeAccess.nativeAddress.toCPointer<ByteVar>()!!)
    }
    val managedAccess = buffer.managedMemoryAccess
    if (managedAccess != null) {
        return managedAccess.backingArray.usePinned { pinned ->
            block(pinned.addressOf(managedAccess.arrayOffset))
        }
    }
    throw CompressionException("Unsupported buffer type: ${buffer::class}")
}

/**
 * Execute a block with a pointer to the buffer's data (write/output path).
 * Handles PooledBuffer unwrapping and ByteArrayBuffer pinning.
 */
@OptIn(ExperimentalForeignApi::class)
private inline fun <R> withOutputPointer(
    buffer: ReadWriteBuffer,
    block: (CPointer<ByteVar>) -> R,
): R {
    // Cast to ReadBuffer to resolve extension ambiguity (ReadWriteBuffer extends both ReadBuffer and WriteBuffer)
    val buf = buffer as ReadBuffer
    val nativeAccess = buf.nativeMemoryAccess
    if (nativeAccess != null) {
        return block(nativeAccess.nativeAddress.toCPointer<ByteVar>()!!)
    }
    val managedAccess = buf.managedMemoryAccess
    if (managedAccess != null) {
        return managedAccess.backingArray.usePinned { pinned ->
            block(pinned.addressOf(managedAccess.arrayOffset))
        }
    }
    throw CompressionException("Unsupported output buffer type: ${buffer::class}")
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
