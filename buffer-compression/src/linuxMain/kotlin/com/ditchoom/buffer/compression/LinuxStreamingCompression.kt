package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteArrayBuffer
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
import kotlinx.cinterop.pin
import kotlinx.cinterop.plus
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.rawPtr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toCPointer
import kotlinx.cinterop.usePinned
import platform.zlib.Z_BUF_ERROR
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_NEED_DICT
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.Z_SYNC_FLUSH
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2
import platform.zlib.deflateReset
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2
import platform.zlib.inflateReset
import platform.zlib.z_stream

/**
 * Linux streaming compressor factory using z_stream for true incremental compression.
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
    return LinuxZlibStreamingCompressor(
        algorithm,
        level,
        bufferFactory,
        outputBufferSize.toIntOrThrow(),
        windowBits,
        bufferFactory.materializeDictionary(dictionary),
    )
}

/**
 * Linux streaming decompressor factory using z_stream for true incremental decompression.
 */
actual fun StreamingDecompressor.Companion.create(
    algorithm: CompressionAlgorithm,
    bufferFactory: BufferFactory,
    outputBufferSize: ByteCount,
    expectedSize: ByteCount,
    dictionary: ReadBuffer?,
): StreamingDecompressor {
    requireDictionarySupport(algorithm, dictionary)
    return LinuxZlibStreamingDecompressor(
        algorithm,
        bufferFactory,
        outputBufferSize.toIntOrThrow(),
        bufferFactory.materializeDictionary(dictionary),
    )
}

/**
 * Holds an output buffer and its native address.
 * For NativeMemoryAccess buffers, the address is direct.
 * For managed (ByteArray-backed) buffers, the backing array is pinned to get a stable address.
 */
@OptIn(ExperimentalForeignApi::class)
private class OutputBuffer(
    val buffer: ReadWriteBuffer,
    val address: Long,
    private val pinnedArray: kotlinx.cinterop.Pinned<ByteArray>? = null,
) {
    fun release() {
        pinnedArray?.unpin()
        (buffer as? PlatformBuffer)?.freeNativeMemory()
    }
}

/**
 * Allocates an output buffer from the bufferFactory and resolves its native address.
 * Supports NativeMemoryAccess (direct pointer) and ManagedMemoryAccess (pinned ByteArray).
 */
@OptIn(ExperimentalForeignApi::class)
private fun BufferFactory.allocateOutputBuffer(size: Int): OutputBuffer {
    val buffer = allocate(size.bytes)
    val readBuf = buffer as ReadBuffer

    // Fast path: buffer has native memory (NativeBuffer, DirectByteBuffer, etc.)
    val nativeAccess = readBuf.nativeMemoryAccess
    if (nativeAccess != null) {
        return OutputBuffer(buffer, nativeAccess.nativeAddress)
    }

    // Slow path: managed memory (ByteArrayBuffer) — pin the backing array
    val managed = readBuf.managedMemoryAccess
    if (managed != null) {
        val array = managed.backingArray
        if (array.isEmpty()) {
            throw CompressionException("Cannot get pointer to empty buffer")
        }
        val pinned = array.pin()
        val address = pinned.addressOf(managed.arrayOffset).rawValue.toLong()
        return OutputBuffer(buffer, address, pinned)
    }

    throw CompressionException(
        "Buffer must have NativeMemoryAccess or ManagedMemoryAccess, got ${buffer::class.simpleName}",
    )
}

/**
 * Linux streaming compressor using zlib z_stream for true incremental compression.
 * Reuses output buffers across iterations to avoid per-iteration malloc/free (matches JVM pattern).
 */
@OptIn(ExperimentalForeignApi::class)
private class LinuxZlibStreamingCompressor(
    private val algorithm: CompressionAlgorithm,
    private val level: CompressionLevel,
    override val bufferFactory: BufferFactory,
    private val outputBufferSize: Int,
    private val customWindowBits: WindowBits = WindowBits.Default,
    private val dictionary: PlatformBuffer? = null,
) : StreamingCompressor {
    private var streamPtr: CPointer<z_stream>? = null
    private var closed = false

    // Reusable output buffer — persists across iterations and calls.
    // Only allocated when null, emitted when full, released on reset/close.
    private var currentOutput: OutputBuffer? = null
    private var currentOutputWritten: Int = 0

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

    private fun ensureOutput() {
        if (currentOutput == null) {
            currentOutput = bufferFactory.allocateOutputBuffer(outputBufferSize)
            currentOutputWritten = 0
        }
    }

    private fun emitFullOutput(onOutput: (ReadBuffer) -> Unit) {
        val out = currentOutput!!
        out.buffer.position(currentOutputWritten)
        out.buffer.resetForRead()
        onOutput(out.buffer)
        currentOutput = null
    }

    private fun emitPartialOutput(onOutput: (ReadBuffer) -> Unit) {
        val out = currentOutput ?: return
        if (currentOutputWritten > 0) {
            out.buffer.position(currentOutputWritten)
            out.buffer.resetForRead()
            onOutput(out.buffer)
        } else {
            out.release()
        }
        currentOutput = null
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
                ensureOutput()
                val out = currentOutput!!
                val available = outputBufferSize - currentOutputWritten
                s.pointed.next_out = (out.address + currentOutputWritten).toCPointer<ByteVar>()!!.reinterpret()
                s.pointed.avail_out = available.convert()

                val result = deflate(s, Z_NO_FLUSH)
                if (result != Z_OK && result != Z_STREAM_END) {
                    throw CompressionException("deflate failed with code: $result")
                }

                val produced = available - s.pointed.avail_out.toInt()
                currentOutputWritten += produced

                when {
                    currentOutputWritten >= outputBufferSize -> emitFullOutput(onOutput)
                    produced == 0 -> {
                        if (currentOutputWritten > 0) {
                            emitPartialOutput(onOutput)
                        } else {
                            break
                        }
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

        while (true) {
            ensureOutput()
            val out = currentOutput!!
            val available = outputBufferSize - currentOutputWritten
            s.pointed.next_out = (out.address + currentOutputWritten).toCPointer<ByteVar>()!!.reinterpret()
            s.pointed.avail_out = available.convert()

            val result = deflate(s, Z_SYNC_FLUSH)
            if (result != Z_OK && result != Z_STREAM_END) {
                throw CompressionException("deflate flush failed with code: $result")
            }

            val produced = available - s.pointed.avail_out.toInt()
            currentOutputWritten += produced

            if (currentOutputWritten >= outputBufferSize) {
                emitFullOutput(onOutput)
            } else {
                break
            }
        }

        emitPartialOutput(onOutput)
    }

    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Compressor is closed" }
        val s = streamPtr ?: throw CompressionException("Stream not initialized")

        s.pointed.next_in = null
        s.pointed.avail_in = 0u

        var finished = false
        while (!finished) {
            ensureOutput()
            val out = currentOutput!!
            val available = outputBufferSize - currentOutputWritten
            s.pointed.next_out = (out.address + currentOutputWritten).toCPointer<ByteVar>()!!.reinterpret()
            s.pointed.avail_out = available.convert()

            val result = deflate(s, Z_FINISH)
            when (result) {
                Z_STREAM_END -> finished = true
                Z_OK -> {}
                else -> throw CompressionException("deflate finish failed with code: $result")
            }

            val produced = available - s.pointed.avail_out.toInt()
            currentOutputWritten += produced

            when {
                currentOutputWritten >= outputBufferSize -> emitFullOutput(onOutput)
                produced == 0 && !finished -> break
            }
        }

        emitPartialOutput(onOutput)
    }

    override fun reset() {
        currentOutput?.release()
        currentOutput = null
        currentOutputWritten = 0
        val s = streamPtr ?: return
        val result = deflateReset(s)
        if (result != Z_OK) {
            deflateEnd(s)
            nativeHeap.free(s.pointed.rawPtr)
            streamPtr = null
            initStream()
        } else {
            // deflateReset does not retain a previously set dictionary; reapply here since
            // initStream() (which also applies it) isn't re-entered on this fast path.
            dictionary?.let { applyDeflateDictionary(s, it) }
        }
    }

    override fun close() {
        if (!closed) {
            currentOutput?.release()
            currentOutput = null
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
 * Linux streaming decompressor using zlib z_stream for true incremental decompression.
 * Reuses output buffers across iterations to avoid per-iteration malloc/free (matches JVM pattern).
 */
@OptIn(ExperimentalForeignApi::class)
private class LinuxZlibStreamingDecompressor(
    private val algorithm: CompressionAlgorithm,
    override val bufferFactory: BufferFactory,
    private val outputBufferSize: Int,
    private val dictionary: PlatformBuffer? = null,
) : StreamingDecompressor {
    private var streamPtr: CPointer<z_stream>? = null
    private var closed = false
    private var streamEnded = false

    // Reusable output buffer — persists across iterations and calls.
    private var currentOutput: OutputBuffer? = null
    private var currentOutputWritten: Int = 0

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

        val windowBits = resolveWindowBits(algorithm, WindowBits.Default)

        val result = inflateInit2(s.ptr, windowBits)

        if (result != Z_OK) {
            nativeHeap.free(s.rawPtr)
            throw CompressionException("inflateInit2 failed with code: $result")
        }

        streamPtr = s.ptr
        streamEnded = false
        // Raw inflate has no in-band Z_NEED_DICT signal, so the dictionary must be applied
        // eagerly. Zlib-wrapped streams signal via Z_NEED_DICT during decompress()/finish().
        if (algorithm == CompressionAlgorithm.Raw) {
            dictionary?.let { applyInflateDictionary(s.ptr, it) }
        }
    }

    private fun ensureOutput() {
        if (currentOutput == null) {
            currentOutput = bufferFactory.allocateOutputBuffer(outputBufferSize)
            currentOutputWritten = 0
        }
    }

    private fun emitFullOutput(onOutput: (ReadBuffer) -> Unit) {
        val out = currentOutput!!
        out.buffer.position(currentOutputWritten)
        out.buffer.resetForRead()
        onOutput(out.buffer)
        currentOutput = null
    }

    private fun emitPartialOutput(onOutput: (ReadBuffer) -> Unit) {
        val out = currentOutput ?: return
        if (currentOutputWritten > 0) {
            out.buffer.position(currentOutputWritten)
            out.buffer.resetForRead()
            onOutput(out.buffer)
        } else {
            out.release()
        }
        currentOutput = null
    }

    // The branch count IS the zlib state machine: inflate()'s result set (Z_OK / Z_STREAM_END /
    // Z_NEED_DICT / error) crossed with the output-chunk states (full / partial / no progress).
    // The loop needs both jumps for distinct states — `continue` retries after installing a
    // dictionary, `break` stops when inflate can make no further progress. Flattening either into
    // a helper that signals loop control through a Boolean would hide the state machine, not
    // clarify it.
    @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
    override fun decompress(
        input: ReadBuffer,
        onOutput: (ReadBuffer) -> Unit,
    ) {
        check(!closed) { "Decompressor is closed" }
        if (streamEnded) return

        val s = streamPtr ?: throw CompressionException("Stream not initialized")

        val remaining = input.remaining()
        if (remaining == 0) return

        val inputPosition = input.position()

        val consumed =
            withInputPointer(input) { inputPtr ->
                s.pointed.next_in = (inputPtr + inputPosition)?.reinterpret()
                s.pointed.avail_in = remaining.convert()

                while (s.pointed.avail_in > 0u && !streamEnded) {
                    ensureOutput()
                    val out = currentOutput!!
                    val available = outputBufferSize - currentOutputWritten
                    s.pointed.next_out = (out.address + currentOutputWritten).toCPointer<ByteVar>()!!.reinterpret()
                    s.pointed.avail_out = available.convert()

                    val result = inflate(s, Z_SYNC_FLUSH)
                    when (result) {
                        Z_OK -> {}
                        Z_STREAM_END -> streamEnded = true
                        Z_NEED_DICT -> {
                            applyDictionaryOrThrow(s, dictionary)
                            // Nothing was produced or consumed by this call; retry the same
                            // inflate() rather than falling through to the produced == 0 check
                            // below, which would read as "no more progress possible".
                            continue
                        }
                        else -> throw CompressionException("inflate failed with code: $result")
                    }

                    val produced = available - s.pointed.avail_out.toInt()
                    currentOutputWritten += produced

                    when {
                        currentOutputWritten >= outputBufferSize -> emitFullOutput(onOutput)
                        produced == 0 -> {
                            if (currentOutputWritten > 0) {
                                emitPartialOutput(onOutput)
                            } else {
                                break
                            }
                        }
                    }
                }

                remaining - s.pointed.avail_in.toInt()
            }

        input.position(inputPosition + consumed)
    }

    override fun flush(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Decompressor is closed" }
        emitPartialOutput(onOutput)
    }

    // Both jumps are distinct zlib stream states: `continue` retries the same inflate() after
    // installing a dictionary (Z_NEED_DICT consumes and produces nothing), `break` stops once
    // zlib leaves output space unused, meaning the stream is drained.
    @Suppress("LoopWithTooManyJumpStatements")
    override fun finish(onOutput: (ReadBuffer) -> Unit) {
        check(!closed) { "Decompressor is closed" }
        if (streamEnded) {
            emitPartialOutput(onOutput)
            return
        }

        val s = streamPtr ?: throw CompressionException("Stream not initialized")

        s.pointed.next_in = null
        s.pointed.avail_in = 0u

        while (!streamEnded) {
            ensureOutput()
            val out = currentOutput!!
            val available = outputBufferSize - currentOutputWritten
            s.pointed.next_out = (out.address + currentOutputWritten).toCPointer<ByteVar>()!!.reinterpret()
            s.pointed.avail_out = available.convert()

            val result = inflate(s, Z_FINISH)
            when (result) {
                Z_OK -> {}
                Z_STREAM_END -> streamEnded = true
                Z_BUF_ERROR -> {
                    // Z_BUF_ERROR with no input means the stream produced all
                    // available output. This is expected for raw deflate streams
                    // without BFINAL=1 (e.g., WebSocket per-message-deflate RFC 7692).
                    streamEnded = true
                }
                Z_NEED_DICT -> {
                    applyDictionaryOrThrow(s, dictionary)
                    // Nothing was produced or consumed by this call; retry the same inflate()
                    // rather than falling through to the avail_out check below, which would
                    // read as "no more output pending".
                    continue
                }
                else -> throw CompressionException("inflate finish failed with code: $result")
            }

            val produced = available - s.pointed.avail_out.toInt()
            currentOutputWritten += produced

            if (currentOutputWritten >= outputBufferSize) {
                emitFullOutput(onOutput)
            } else if (s.pointed.avail_out > 0u) {
                break
            }
        }

        emitPartialOutput(onOutput)
    }

    override fun reset() {
        currentOutput?.release()
        currentOutput = null
        currentOutputWritten = 0
        val s = streamPtr ?: return
        val result = inflateReset(s)
        if (result != Z_OK) {
            inflateEnd(s)
            nativeHeap.free(s.pointed.rawPtr)
            streamPtr = null
            initStream()
        } else {
            streamEnded = false
            // inflateReset does not retain a previously set dictionary; reapply for raw
            // mode immediately (see the same note in initStream()). Zlib-wrapped mode
            // reapplies reactively via Z_NEED_DICT.
            if (algorithm == CompressionAlgorithm.Raw) {
                dictionary?.let { applyInflateDictionary(s, it) }
            }
        }
    }

    override fun close() {
        if (!closed) {
            currentOutput?.release()
            currentOutput = null
            streamPtr?.let {
                inflateEnd(it)
                nativeHeap.free(it.pointed.rawPtr)
            }
            streamPtr = null
            closed = true
        }
    }
}

/**
 * Execute a block with a pointer to the buffer's data.
 * Handles pinning for ByteArrayBuffer to ensure the pointer remains valid.
 */
@OptIn(ExperimentalForeignApi::class)
private inline fun <R> withInputPointer(
    buffer: ReadBuffer,
    block: (CPointer<ByteVar>) -> R,
): R =
    when {
        buffer.nativeMemoryAccess != null -> block(buffer.nativeMemoryAccess!!.nativeAddress.toCPointer<ByteVar>()!!)
        buffer is ByteArrayBuffer -> {
            val array = buffer.backingArray
            if (array.isEmpty()) {
                throw CompressionException("Cannot get pointer to empty buffer")
            }
            array.usePinned { pinned ->
                block(pinned.addressOf(buffer.arrayOffset))
            }
        }
        buffer.managedMemoryAccess != null -> {
            val managed = buffer.managedMemoryAccess!!
            val array = managed.backingArray
            if (array.isEmpty()) {
                throw CompressionException("Cannot get pointer to empty buffer")
            }
            array.usePinned { pinned ->
                block(pinned.addressOf(managed.arrayOffset))
            }
        }
        else -> throw CompressionException(
            "Buffer must have NativeMemoryAccess or ManagedMemoryAccess, got ${buffer::class.simpleName}",
        )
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
