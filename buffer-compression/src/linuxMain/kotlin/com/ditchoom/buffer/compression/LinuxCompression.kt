package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteArrayBuffer
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.NativeMemoryAccess
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.managedMemoryAccess
import com.ditchoom.buffer.nativeMemoryAccess
import com.ditchoom.buffer.writeBytes
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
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
import platform.posix.memcpy
import platform.zlib.Z_DEFLATED
import platform.zlib.Z_FINISH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.compressBound
import platform.zlib.deflate
import platform.zlib.deflateEnd
import platform.zlib.deflateInit2
import platform.zlib.deflateSetDictionary
import platform.zlib.inflateSetDictionary
import platform.zlib.z_stream

/**
 * Linux supports synchronous compression via system zlib.
 */
actual val supportsSyncCompression: Boolean = true
actual val supportsRawDeflate: Boolean = true
actual val supportsStatefulFlush: Boolean = true

// Linux native zlib's deflateInit2 honors the windowBits argument.
actual val supportsCustomWindowBits: Boolean = true

// Linux native zlib exposes deflateSetDictionary/inflateSetDictionary directly.
actual val supportsPresetDictionary: Boolean = true

/**
 * Materializes an optional dictionary [ReadBuffer] into an owned [PlatformBuffer], consuming
 * the source buffer fully (the "consume once, retain internally" contract on the streaming
 * `create()` factories). No native-pointer resolution happens here — that's done per-call by
 * [withBufferPointer], since a managed buffer's backing array is only safely dereferenced
 * while pinned for that call.
 */
internal fun BufferFactory.materializeDictionary(dictionary: ReadBuffer?): PlatformBuffer? {
    if (dictionary == null) return null
    val owned = allocate(dictionary.remaining().bytes)
    owned.write(dictionary)
    owned.resetForRead()
    return owned
}

/**
 * Applies [dictionary] via `deflateSetDictionary`. Must be called immediately after
 * `deflateInit2`/`deflateReset`, before any `deflate()` call (zlib-wrapped), or before any
 * `deflate()` call / at a block boundary (raw) — see the zlib manual on `deflateSetDictionary`.
 */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal fun applyDeflateDictionary(
    stream: CPointer<z_stream>,
    dictionary: ReadBuffer,
) {
    val result =
        withBufferPointer(dictionary) { ptr ->
            deflateSetDictionary(stream, ptr.reinterpret(), dictionary.remaining().convert())
        }
    if (result != Z_OK) {
        throw CompressionException("deflateSetDictionary failed with code: $result")
    }
}

/**
 * Applies [dictionary] via `inflateSetDictionary`. For raw inflate this can be called any
 * time before the data needing it; for zlib-wrapped streams it must be called right after an
 * `inflate()` call returns `Z_NEED_DICT` — see the zlib manual on `inflateSetDictionary`.
 */
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
internal fun applyInflateDictionary(
    stream: CPointer<z_stream>,
    dictionary: ReadBuffer,
): Int =
    withBufferPointer(dictionary) { ptr ->
        inflateSetDictionary(stream, ptr.reinterpret(), dictionary.remaining().convert())
    }

/**
 * Helper to copy memory with platform-appropriate size_t conversion.
 */
@Suppress("NOTHING_TO_INLINE")
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
private inline fun copyMemory(
    dst: CPointer<ByteVar>?,
    src: CPointer<ByteVar>?,
    size: Int,
) {
    memcpy(dst, src, size.convert())
}

/**
 * Helper to get compress bound with platform-appropriate size_t conversion.
 */
@Suppress("NOTHING_TO_INLINE")
@OptIn(ExperimentalForeignApi::class, UnsafeNumber::class)
private inline fun getCompressBound(size: Int): Int = compressBound(size.convert()).convert()

/**
 * Linux implementation using system zlib with direct buffer access.
 */
@OptIn(ExperimentalForeignApi::class)
actual fun compress(
    buffer: ReadBuffer,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    dictionary: ReadBuffer?,
): CompressionResult =
    try {
        requireDictionarySupport(algorithm, dictionary)
        val remaining = buffer.remaining()
        if (remaining == 0) {
            CompressionResult.Success(createEmptyCompressed(algorithm))
        } else {
            val result = compressWithZStream(buffer, algorithm, level, dictionary)
            CompressionResult.Success(result)
        }
    } catch (e: CompressionException) {
        CompressionResult.Failure("Compression failed: ${e.message}", e)
    } catch (e: IllegalStateException) {
        CompressionResult.Failure("Compression failed: ${e.message}", e)
    }

@OptIn(ExperimentalForeignApi::class)
actual fun decompress(
    buffer: ReadBuffer,
    algorithm: CompressionAlgorithm,
    dictionary: ReadBuffer?,
): CompressionResult =
    try {
        requireDictionarySupport(algorithm, dictionary)
        CompressionResult.Success(decompressWithZStream(buffer, algorithm, dictionary))
    } catch (e: CompressionException) {
        CompressionResult.Failure("Decompression failed: ${e.message}", e)
    } catch (e: IllegalStateException) {
        CompressionResult.Failure("Decompression failed: ${e.message}", e)
    }

/**
 * Compress buffer using z_stream for direct buffer access.
 * No memory copying - writes directly to output buffer.
 */
@OptIn(ExperimentalForeignApi::class)
private fun compressWithZStream(
    input: ReadBuffer,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    dictionary: ReadBuffer?,
): PlatformBuffer {
    val inputSize = input.remaining()
    val inputPosition = input.position()

    // Allocate output buffer sized for worst case
    val maxOutputSize = getCompressBound(inputSize) + 32
    val output = BufferFactory.deterministic().allocate(maxOutputSize.bytes, ByteOrder.BIG_ENDIAN)
    val outputPtr = (output as NativeMemoryAccess).nativeAddress.toCPointer<ByteVar>()!!

    val s = nativeHeap.alloc<z_stream>()
    try {
        s.zalloc = null
        s.zfree = null
        s.opaque = null

        val windowBits = resolveWindowBits(algorithm, WindowBits.Default)

        var result =
            deflateInit2(
                s.ptr,
                level.value,
                Z_DEFLATED,
                windowBits,
                8,
                0,
            )

        if (result != Z_OK) {
            throw CompressionException("deflateInit2 failed with code: $result")
        }

        // Must be set immediately after init, before the first deflate() call.
        dictionary?.let { applyDeflateDictionary(s.ptr, it) }

        withBufferPointer(input) { inputPtr ->
            s.next_in = (inputPtr + inputPosition)?.reinterpret()
            s.avail_in = inputSize.convert()
            s.next_out = outputPtr.reinterpret()
            s.avail_out = maxOutputSize.convert()

            result = deflate(s.ptr, Z_FINISH)
        }
        deflateEnd(s.ptr)

        if (result != Z_STREAM_END) {
            throw CompressionException("deflate failed with code: $result")
        }

        val compressedSize = maxOutputSize - s.avail_out.toInt()

        // Advance input position
        input.position(inputPosition + inputSize)

        // Set position and limit - no copy needed
        output.position(compressedSize)
        output.resetForRead()
        return output
    } finally {
        nativeHeap.free(s.rawPtr)
    }
}

/** The output of a one-shot decompression: one native buffer, replaced by one of twice the size when it is full. */
@OptIn(ExperimentalForeignApi::class)
private class GrowingOutput(
    private var size: Int,
) {
    var buffer: PlatformBuffer = allocate(size)
        private set
    private var written = 0

    private fun allocate(size: Int) = BufferFactory.deterministic().allocate(size.bytes, ByteOrder.BIG_ENDIAN)

    private fun addressOf(buffer: PlatformBuffer) = (buffer as NativeMemoryAccess).nativeAddress.toCPointer<ByteVar>()!!

    fun lendTo(stream: z_stream) {
        stream.next_out = (addressOf(buffer) + written)?.reinterpret()
        stream.avail_out = (size - written).convert()
    }

    fun takeBack(stream: z_stream) {
        written = size - stream.avail_out.toInt()
    }

    fun grow() {
        val larger = allocate(size * 2)
        copyMemory(addressOf(larger), addressOf(buffer), written)
        buffer.freeNativeMemory()
        buffer = larger
        size *= 2
    }

    fun finished(): PlatformBuffer {
        buffer.position(written)
        buffer.resetForRead()
        return buffer
    }
}

/**
 * Decompress buffer using z_stream for direct buffer access.
 */
@OptIn(ExperimentalForeignApi::class)
private fun decompressWithZStream(
    input: ReadBuffer,
    algorithm: CompressionAlgorithm,
    dictionary: ReadBuffer?,
): PlatformBuffer {
    val inputSize = input.remaining()
    val inputPosition = input.position()
    val end = StreamEnd(algorithm)
    end.give(input)
    end.requireAny()

    val stream = openInflateStream(algorithm, dictionary)
    val s = stream.pointed
    val output = GrowingOutput(maxOf(inputSize * 4, 1024))
    try {
        var ended = false
        withBufferPointer(input) { inputPtr ->
            s.next_in = (inputPtr + inputPosition)?.reinterpret()
            s.avail_in = inputSize.convert()
            while (goesOn(stream, algorithm, ended)) {
                ended = false
                output.lendTo(s)
                ended = inflateStep(stream, dictionary, Z_FINISH)
                output.takeBack(s)
                if (ended) continue
                if (s.avail_out == 0u) {
                    output.grow()
                } else if (s.avail_in == 0u) {
                    break
                }
            }
        }
        val unread = s.avail_in.toInt()
        s.avail_in = 0u
        end.require { closing -> inflaterStand(stream, ended, unread.toLong(), closing) }
        input.position(inputPosition + inputSize - unread)
        return output.finished()
    } catch (refused: CompressionException) {
        output.buffer.freeNativeMemory()
        throw refused
    } finally {
        closeInflateStream(stream)
    }
}

/**
 * Execute a block with a pointer to the buffer's data.
 * Handles pinning for ByteArrayBuffer to ensure the pointer remains valid.
 */
@OptIn(ExperimentalForeignApi::class)
private inline fun <R> withBufferPointer(
    buffer: ReadBuffer,
    block: (CPointer<ByteVar>) -> R,
): R =
    when {
        buffer is NativeMemoryAccess -> block(buffer.nativeAddress.toCPointer<ByteVar>()!!)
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

/**
 * Create empty compressed data for different formats.
 */
private fun createEmptyCompressed(algorithm: CompressionAlgorithm): PlatformBuffer {
    val bytes =
        when (algorithm) {
            CompressionAlgorithm.Deflate -> {
                // Empty zlib stream
                byteArrayOf(0x78, 0x01, 0x01, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00, 0x00, 0x01)
            }
            CompressionAlgorithm.Raw -> {
                // Empty raw deflate
                byteArrayOf(0x01, 0x00, 0x00, 0xFF.toByte(), 0xFF.toByte())
            }
            CompressionAlgorithm.Gzip -> {
                // Empty gzip: header + empty deflate + trailer (CRC=0, size=0)
                byteArrayOf(
                    0x1F,
                    0x8B.toByte(),
                    0x08,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0xFF.toByte(),
                    0x03,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                    0x00,
                )
            }
        }
    val buffer = BufferFactory.deterministic().allocate(bytes.size.bytes, ByteOrder.BIG_ENDIAN)
    buffer.writeBytes(bytes)
    buffer.resetForRead()
    return buffer
}
