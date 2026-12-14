package com.ditchoom.buffer.stream

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.pool.segmentsRunTotal

/**
 * Represents a stream of buffer chunks for protocol parsing.
 */
interface BufferStream {
    /**
     * Processes buffer chunks as they arrive via callback.
     * Each chunk should be processed and released before the next arrives.
     */
    fun forEachChunk(handler: (BufferChunk) -> Unit)

    /**
     * Total bytes available (if known), or -1 for streaming data.
     */
    val contentLength: Long
}

/**
 * A chunk of data from a stream.
 */
data class BufferChunk(
    val buffer: ReadBuffer,
    val isLast: Boolean,
    val offset: Long, // Byte offset in the overall stream
)

/**
 * Creates a BufferStream from a ReadBuffer, splitting into chunks.
 * Uses slicing to avoid copying data. [chunkSize] is the most bytes one chunk carries.
 */
fun BufferStream(
    buffer: ReadBuffer,
    chunkSize: ByteCount = 1.KiB,
): BufferStream = ReadBufferStream(buffer, chunkSize.toIntOrThrow())

private class ReadBufferStream(
    private val source: ReadBuffer,
    private val chunkSize: Int,
) : BufferStream {
    override val contentLength: Long = source.remaining().toLong()

    override fun forEachChunk(handler: (BufferChunk) -> Unit) {
        var offset = 0L
        val totalSize = source.remaining()
        while (source.remaining() > 0) {
            val remaining = source.remaining()
            val size = minOf(chunkSize, remaining)
            val isLast = offset + size >= totalSize

            val oldLimit = source.limit()
            source.setLimit(source.position() + size)
            val slice = source.slice()
            source.setLimit(oldLimit)
            source.position(source.position() + size)

            handler(BufferChunk(slice, isLast, offset))
            offset += size
        }
    }
}

/**
 * Collects a BufferStream into a single ReadBuffer.
 * For small streams, this creates a single contiguous buffer.
 */
fun BufferStream.collectToBuffer(pool: BufferPool): ReadBuffer {
    val processor = StreamProcessor.create(pool)
    forEachChunk { chunk ->
        processor.append(chunk.buffer)
    }
    return processor.readBuffer(processor.available())
}

/**
 * Stream processor for parsing protocols that span multiple chunks.
 *
 * Design principles:
 * - Returns slices when data is within a single chunk (common case)
 * - Copies only when data spans chunk boundaries
 * - Chunks are released automatically when fully consumed
 *
 * Example usage:
 * ```kotlin
 * val processor = StreamProcessor.create(pool)
 *
 * for (chunk in channel) {
 *     processor.append(chunk)
 *
 *     while (processor.available() >= HEADER_SIZE) {
 *         val length = processor.peekInt()
 *         if (processor.available() >= HEADER_SIZE + length) {
 *             processor.skip(HEADER_SIZE)
 *             val payload = processor.readBuffer(length)
 *             handleMessage(payload)
 *         } else {
 *             break
 *         }
 *     }
 * }
 *
 * processor.release()
 * ```
 *
 * There is one ingress, [append] of [ByteSegments]; a plain chunk is appended with the `append(chunk)` extension
 * (`import com.ditchoom.buffer.stream.append`), which wraps it as a one-run [ByteSegments] without allocating. What
 * should happen to the bytes on the way in (decompress, unmask, checksum) is a [StreamTransform], applied by the
 * processor itself, never a wrapper around it:
 * ```kotlin
 * val processor = StreamProcessor.create(pool, transform = StreamTransform.decompression(CompressionAlgorithm.Gzip))
 * processor.append(compressedChunk)   // reads see the plain bytes
 * ```
 */
interface StreamProcessor : SegmentSink {
    /**
     * The one way in: appends [segments] and takes them over. The caller's handle is dead at the call, and each run
     * goes back to its pool once the stream has been read past it ([finish] and [release] give back what is still
     * held). With a [StreamTransform], the segments go through it first and the processor holds what it emits.
     *
     * A plain [ReadBuffer] chunk goes in through the `append(chunk)` extension of [SegmentSink], which cannot be
     * overridden, so a class that wraps a processor cannot forward one ingress past a rule it keeps for the other.
     */
    override fun append(segments: ByteSegments)

    /**
     * Returns total bytes available for reading across all chunks.
     */
    fun available(): Int

    /**
     * Peeks at a byte without consuming it.
     * @param offset byte offset from current position (default 0)
     */
    fun peekByte(offset: Int = 0): Byte

    /**
     * Peeks at a Short without consuming it.
     * @param offset byte offset from current position (default 0)
     */
    fun peekShort(offset: Int = 0): Short

    /**
     * Peeks at an Int without consuming it.
     * @param offset byte offset from current position (default 0)
     */
    fun peekInt(offset: Int = 0): Int

    /**
     * Peeks at a Long without consuming it.
     * @param offset byte offset from current position (default 0)
     */
    fun peekLong(offset: Int = 0): Long

    /**
     * Returns a non-consuming view starting at [offset] bytes from the current position,
     * containing up to [maxBytes] bytes. The stream's position and chunk state are
     * unchanged on return; the caller is responsible for releasing the returned view
     * (e.g. via [PlatformBuffer.freeNativeMemory]) — same contract as [readBuffer].
     *
     * Returns `null` if no bytes are available past [offset] (i.e. `available <= offset`).
     * Otherwise the returned view contains exactly `min(maxBytes, available - offset)`
     * bytes — fewer than [maxBytes] when the stream has not yet received that many
     * bytes past [offset]. Callers can drive a user-supplied length codec against the
     * view; if decode fails with [IndexOutOfBoundsException] (or a platform-specific
     * underflow exception) because the view is short, the caller signals
     * "needs more data" and retries on the next chunk.
     *
     * The implementation returns a slice of the underlying chunk when the view fits
     * in a single chunk, and copies into a pool-acquired buffer when the view spans
     * chunk boundaries. Framing fields are typically short (≤10 bytes), so the copy
     * cost is bounded.
     *
     * @param offset Byte offset from current position. Must be ≥ 0.
     * @param maxBytes Maximum bytes the view should contain. Must be ≥ 1.
     */
    fun peekBuffer(
        offset: Int,
        maxBytes: Int,
    ): ReadBuffer?

    /**
     * Finds the first mismatch between stream data and the given pattern.
     * Optimized to compare using Long/Int primitives when possible.
     *
     * @return -1 if the patterns match completely, or the index of first mismatch
     */
    fun peekMismatch(pattern: ReadBuffer): Int

    /**
     * Checks if the next bytes match the given pattern.
     */
    fun peekMatches(pattern: ReadBuffer): Boolean

    /**
     * Reads a byte, consuming it.
     */
    fun readByte(): Byte

    /**
     * Reads an unsigned byte (0-255), consuming it.
     */
    fun readUnsignedByte(): Int

    /**
     * Reads a Short, consuming it.
     */
    fun readShort(): Short

    /**
     * Reads an Int, consuming it.
     */
    fun readInt(): Int

    /**
     * Reads a Long, consuming it.
     */
    fun readLong(): Long

    /**
     * Reads a buffer of exactly [size] bytes.
     *
     * The returned buffer has [ReadBuffer.remaining] == [size] and is ready to read
     * from its current position. **Do not assume position is 0** — the buffer may be
     * a view/slice of a larger chunk where position > 0 is correct.
     *
     * Returns the chunk directly when data fits exactly, or a slice when contiguous.
     * Copies when data spans multiple chunks.
     *
     * The returned buffer is not released back to the pool. For proper pool recycling,
     * prefer [readBufferScoped].
     */
    fun readBuffer(size: Int): ReadBuffer

    /**
     * Reads exactly [size] bytes and passes them to [block], then releases the buffer back to
     * the pool. The buffer must not escape the [block] scope — copy data if you need it longer.
     *
     * Prefer this over [readBuffer] when pool recycling matters.
     */
    fun <T> readBufferScoped(
        size: Int,
        block: ReadBuffer.() -> T,
    ): T

    /**
     * Skips [count] bytes.
     */
    fun skip(count: Int)

    /**
     * Signals that all data has been appended and flushes any buffered data.
     * Call this after appending all chunks but before reading final data.
     *
     * This is important for transforms that buffer data (e.g., decompression).
     * The default implementation does nothing.
     */
    override fun finish() {}

    /**
     * Releases all resources. Call when done processing.
     * Implicitly calls [finish] if not already called.
     */
    override fun release()

    companion object {
        /** A processor that applies [transform] to everything appended before it holds the bytes. */
        fun create(
            pool: BufferPool,
            byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
            transform: StreamTransform = StreamTransform.None,
        ): StreamProcessor = DefaultStreamProcessor(pool, byteOrder, transform)
    }
}

private const val BYTE_MASK = 0xFF
private const val SHORT_MASK = 0xFFFF
private const val BYTE_1_SHIFT = 8
private const val BYTE_2_SHIFT = 16
private const val BYTE_3_SHIFT = 24
private const val BYTE_4_SHIFT = 32
private const val BYTE_5_SHIFT = 40
private const val BYTE_6_SHIFT = 48
private const val BYTE_7_SHIFT = 56
private const val WORD_BYTE_3 = 3
private const val WORD_BYTE_4 = 4
private const val WORD_BYTE_5 = 5
private const val WORD_BYTE_6 = 6
private const val WORD_BYTE_7 = 7

/**
 * Default implementation of StreamProcessor.
 */
@OptIn(InternalBufferApi::class)
internal class DefaultStreamProcessor(
    private val pool: BufferPool,
    private val byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
    transform: StreamTransform = StreamTransform.None,
) : StreamProcessor {
    // Every appended byte is a run of a ByteSegments handle (a plain chunk is a one-run handle): one shape to read.
    private val held = SegmentQueue()
    private var totalAvailable = 0

    /** Where the transform's output lands: this processor's own held bytes. */
    private val holding =
        object : SegmentSink {
            override fun append(segments: ByteSegments) = hold(segments)

            override fun release() = releaseHeld()
        }

    /** The single ingress: the transform's stage in front of [holding] (which is itself when there is no transform). */
    private val ingress: SegmentSink = transform.applyTo(holding)

    /** The stream's first piece: the head run's unread bytes. */
    private fun head(): ReadBuffer = held.headWindow()

    /** Reads [n] bytes of the head run (the caller read them from [head]); the run goes back once it is used up. */
    private fun consumeHead(n: Int) {
        totalAvailable -= n
        held.runConsumed(n)
    }

    private fun assembleShort(
        b0: Int,
        b1: Int,
    ): Short =
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            ((b0 shl BYTE_1_SHIFT) or b1).toShort()
        } else {
            ((b1 shl BYTE_1_SHIFT) or b0).toShort()
        }

    private fun assembleInt(
        b0: Int,
        b1: Int,
        b2: Int,
        b3: Int,
    ): Int =
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            (b0 shl BYTE_3_SHIFT) or (b1 shl BYTE_2_SHIFT) or (b2 shl BYTE_1_SHIFT) or b3
        } else {
            (b3 shl BYTE_3_SHIFT) or (b2 shl BYTE_2_SHIFT) or (b1 shl BYTE_1_SHIFT) or b0
        }

    private fun assembleLong(
        b0: Int,
        b1: Int,
        b2: Int,
        b3: Int,
        b4: Int,
        b5: Int,
        b6: Int,
        b7: Int,
    ): Long =
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            (b0.toLong() shl BYTE_7_SHIFT) or (b1.toLong() shl BYTE_6_SHIFT) or
                (b2.toLong() shl BYTE_5_SHIFT) or (b3.toLong() shl BYTE_4_SHIFT) or
                (b4.toLong() shl BYTE_3_SHIFT) or (b5.toLong() shl BYTE_2_SHIFT) or
                (b6.toLong() shl BYTE_1_SHIFT) or b7.toLong()
        } else {
            (b7.toLong() shl BYTE_7_SHIFT) or (b6.toLong() shl BYTE_6_SHIFT) or
                (b5.toLong() shl BYTE_5_SHIFT) or (b4.toLong() shl BYTE_4_SHIFT) or
                (b3.toLong() shl BYTE_3_SHIFT) or (b2.toLong() shl BYTE_2_SHIFT) or
                (b1.toLong() shl BYTE_1_SHIFT) or b0.toLong()
        }

    override fun append(segments: ByteSegments) = ingress.append(segments)

    override fun finish() = ingress.finish()

    private fun hold(segments: ByteSegments) {
        val owned = segments.giveAway()
        val handle = handleOf(owned)
        if (segmentsRunTotal(handle) == 0) {
            owned.close()
            return
        }
        totalAvailable += owned.size.toIntOrThrow()
        held.append(handle)
    }

    override fun available(): Int = totalAvailable

    override fun peekByte(offset: Int): Byte {
        require(totalAvailable > offset) { "Not enough data: need ${offset + 1}, have $totalAvailable" }
        val piece = held.walkTo(offset)
        return piece.get(piece.position() + held.walkIn)
    }

    override fun peekShort(offset: Int): Short {
        require(totalAvailable >= offset + Short.SIZE_BYTES) { "Not enough data for Short at offset $offset" }

        val chunk = head()
        if (chunk.remaining() >= offset + Short.SIZE_BYTES && chunk.byteOrder == byteOrder) {
            return chunk.getShort(chunk.position() + offset)
        }

        return assembleShort(
            peekByte(offset).toInt() and BYTE_MASK,
            peekByte(offset + 1).toInt() and BYTE_MASK,
        )
    }

    override fun peekInt(offset: Int): Int {
        require(totalAvailable >= offset + Int.SIZE_BYTES) { "Not enough data for Int at offset $offset" }

        val chunk = head()
        if (chunk.remaining() >= offset + Int.SIZE_BYTES && chunk.byteOrder == byteOrder) {
            return chunk.getInt(chunk.position() + offset)
        }

        return assembleInt(
            peekByte(offset).toInt() and BYTE_MASK,
            peekByte(offset + 1).toInt() and BYTE_MASK,
            peekByte(offset + 2).toInt() and BYTE_MASK,
            peekByte(offset + WORD_BYTE_3).toInt() and BYTE_MASK,
        )
    }

    override fun peekLong(offset: Int): Long {
        require(totalAvailable >= offset + Long.SIZE_BYTES) { "Not enough data for Long at offset $offset" }

        val chunk = head()
        if (chunk.remaining() >= offset + Long.SIZE_BYTES && chunk.byteOrder == byteOrder) {
            return chunk.getLong(chunk.position() + offset)
        }

        return assembleLong(
            peekByte(offset).toInt() and BYTE_MASK,
            peekByte(offset + 1).toInt() and BYTE_MASK,
            peekByte(offset + 2).toInt() and BYTE_MASK,
            peekByte(offset + WORD_BYTE_3).toInt() and BYTE_MASK,
            peekByte(offset + WORD_BYTE_4).toInt() and BYTE_MASK,
            peekByte(offset + WORD_BYTE_5).toInt() and BYTE_MASK,
            peekByte(offset + WORD_BYTE_6).toInt() and BYTE_MASK,
            peekByte(offset + WORD_BYTE_7).toInt() and BYTE_MASK,
        )
    }

    override fun peekBuffer(
        offset: Int,
        maxBytes: Int,
    ): ReadBuffer? {
        require(offset >= 0) { "offset must be >= 0, was $offset" }
        require(maxBytes >= 1) { "maxBytes must be >= 1, was $maxBytes" }
        if (totalAvailable <= offset) return null
        val size = minOf(maxBytes, totalAvailable - offset)
        return peekBufferHeld(offset, size)
    }

    override fun peekMismatch(pattern: ReadBuffer): Int {
        val patternSize = pattern.remaining()
        if (totalAvailable < patternSize) return minOf(totalAvailable, patternSize)
        if (patternSize == 0) return -1

        val patternPos = pattern.position()
        val firstChunk = head()

        // Fast path: pattern fits entirely in first chunk - use primitive comparisons.
        // Both reads stay within [pos, pos+patternSize) (guarded by remaining() >= patternSize on the
        // chunk and pattern), so the hot 8-byte loop uses the unchecked accessors to skip per-element
        // bounds checks on non-JIT backends (see ReadBuffer.getUnchecked).
        if (firstChunk.remaining() >= patternSize) {
            val chunkPos = firstChunk.position()
            var offset = 0

            // Compare 8 bytes at a time using Long
            while (offset + Long.SIZE_BYTES <= patternSize) {
                val chunkLong = firstChunk.getLongUnchecked(chunkPos + offset)
                val patternLong = pattern.getLongUnchecked(patternPos + offset)
                if (chunkLong != patternLong) {
                    // Find exact mismatch byte within this Long
                    return offset + findMismatchInLong(chunkLong, patternLong)
                }
                offset += Long.SIZE_BYTES
            }

            // Compare 4 bytes using Int
            if (offset + Int.SIZE_BYTES <= patternSize) {
                val chunkInt = firstChunk.getInt(chunkPos + offset)
                val patternInt = pattern.getInt(patternPos + offset)
                if (chunkInt != patternInt) {
                    return offset + findMismatchInInt(chunkInt, patternInt)
                }
                offset += Int.SIZE_BYTES
            }

            // Compare 2 bytes using Short
            if (offset + Short.SIZE_BYTES <= patternSize) {
                val chunkShort = firstChunk.getShort(chunkPos + offset)
                val patternShort = pattern.getShort(patternPos + offset)
                if (chunkShort != patternShort) {
                    return offset + findMismatchInShort(chunkShort, patternShort)
                }
                offset += Short.SIZE_BYTES
            }

            // Compare remaining byte
            if (offset < patternSize) {
                if (firstChunk.getUnchecked(chunkPos + offset) != pattern.getUnchecked(patternPos + offset)) {
                    return offset
                }
            }

            return -1
        }

        // Slow path: pattern spans chunks - compare byte by byte
        for (i in 0 until patternSize) {
            if (peekByte(i) != pattern.get(patternPos + i)) return i
        }
        return -1
    }

    override fun peekMatches(pattern: ReadBuffer): Boolean = peekMismatch(pattern) < 0

    // Find first mismatched byte index within a Long (big-endian)
    private fun findMismatchInLong(
        a: Long,
        b: Long,
    ): Int {
        val xor = a xor b
        return xor.countLeadingZeroBits() / Byte.SIZE_BITS
    }

    // Find first mismatched byte index within an Int (big-endian)
    private fun findMismatchInInt(
        a: Int,
        b: Int,
    ): Int {
        val xor = a xor b
        return xor.countLeadingZeroBits() / Byte.SIZE_BITS
    }

    // Find first mismatched byte index within a Short (big-endian)
    private fun findMismatchInShort(
        a: Short,
        b: Short,
    ): Int {
        val xor = (a.toInt() xor b.toInt()) and SHORT_MASK
        // countLeadingZeroBits on Int counts 16 extra zeros, subtract them
        return (xor.countLeadingZeroBits() - Short.SIZE_BITS) / Byte.SIZE_BITS
    }

    override fun readByte(): Byte {
        require(totalAvailable >= 1) { "No data available" }
        val piece = head()
        val byte = piece.get(piece.position())
        consumeHead(1)
        return byte
    }

    override fun readUnsignedByte(): Int = readByte().toInt() and BYTE_MASK

    override fun readShort(): Short {
        require(totalAvailable >= Short.SIZE_BYTES) { "Not enough data for Short" }
        val piece = head()
        if (piece.remaining() >= Short.SIZE_BYTES && piece.byteOrder == byteOrder) {
            val value = piece.getShort(piece.position())
            consumeHead(Short.SIZE_BYTES)
            return value
        }
        return assembleShort(
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
        )
    }

    override fun readInt(): Int {
        require(totalAvailable >= Int.SIZE_BYTES) { "Not enough data for Int" }
        val piece = head()
        if (piece.remaining() >= Int.SIZE_BYTES && piece.byteOrder == byteOrder) {
            val value = piece.getInt(piece.position())
            consumeHead(Int.SIZE_BYTES)
            return value
        }
        return assembleInt(
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
        )
    }

    override fun readLong(): Long {
        require(totalAvailable >= Long.SIZE_BYTES) { "Not enough data for Long" }
        val piece = head()
        if (piece.remaining() >= Long.SIZE_BYTES && piece.byteOrder == byteOrder) {
            val value = piece.getLong(piece.position())
            consumeHead(Long.SIZE_BYTES)
            return value
        }
        return assembleLong(
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
        )
    }

    override fun readBuffer(size: Int): ReadBuffer {
        require(totalAvailable >= size) { "Not enough data: need $size, have $totalAvailable" }
        return readBufferHeld(size)
    }

    override fun <T> readBufferScoped(
        size: Int,
        block: ReadBuffer.() -> T,
    ): T {
        require(totalAvailable >= size) { "Not enough data: need $size, have $totalAvailable" }
        return readBufferScopedHeld(size, block)
    }

    override fun skip(count: Int) {
        require(totalAvailable >= count) { "Not enough data to skip: need $count, have $totalAvailable" }
        var remaining = count
        while (remaining > 0) {
            val toSkip = minOf(remaining, held.headRunRemaining())
            consumeHead(toSkip)
            remaining -= toSkip
        }
    }

    override fun release() = ingress.release()

    private fun releaseHeld() {
        held.releaseAll()
        totalAvailable = 0
    }

    // ---- reads: the head is a run, and runs after it are walked

    private fun peekBufferHeld(
        offset: Int,
        size: Int,
    ): ReadBuffer {
        val piece = held.walkTo(offset)
        val inPiece = held.walkIn
        if (piece.remaining() - inPiece >= size) {
            // One run: a slice of it keeps the run's memory out of the pool until the caller frees it.
            return segmentsRunSlice(held.walkHandle(), held.walkRun(), held.walkRunStart() + inPiece, size)
        }
        val merged = pool.acquire(size.bytes)
        var copied = 0
        var from = inPiece
        var view = piece
        while (true) {
            val toCopy = minOf(size - copied, view.remaining() - from)
            val savedPosition = view.position()
            val savedLimit = view.limit()
            view.position(savedPosition + from)
            view.setLimit(savedPosition + from + toCopy)
            merged.write(view)
            view.setLimit(savedLimit)
            view.position(savedPosition)
            copied += toCopy
            if (copied == size) break
            from = 0
            held.walkNext()
            view = held.walkView()
        }
        merged.resetForRead()
        return merged
    }

    private fun readBufferHeld(size: Int): ReadBuffer {
        if (size == 0) {
            val empty = pool.acquire(0.bytes)
            empty.resetForRead()
            return empty
        }
        if (held.headRunRemaining() >= size) {
            val slice = segmentsRunSlice(held.headHandle(), held.headRunIndex(), held.headRunOffset(), size)
            consumeHead(size)
            return slice
        }
        return copyFromHead(size)
    }

    /** [size] bytes across pieces, copied once into a pool buffer; the pieces are consumed. */
    private fun copyFromHead(size: Int): ReadBuffer = copyFromHeadInto(pool.acquire(size.bytes), size)

    private fun <B> copyFromHeadInto(
        merged: B,
        size: Int,
    ): B where B : ReadBuffer, B : WriteBuffer {
        var remaining = size
        while (remaining > 0) {
            val piece = head()
            val toCopy = minOf(remaining, piece.remaining())
            val savedPosition = piece.position()
            val savedLimit = piece.limit()
            piece.setLimit(savedPosition + toCopy)
            merged.write(piece)
            piece.setLimit(savedLimit)
            piece.position(savedPosition)
            consumeHead(toCopy)
            remaining -= toCopy
        }
        merged.resetForRead()
        return merged
    }

    private fun <T> readBufferScopedHeld(
        size: Int,
        block: ReadBuffer.() -> T,
    ): T {
        if (size == 0) {
            val empty = pool.acquire(0.bytes)
            empty.resetForRead()
            return try {
                block(empty)
            } finally {
                freeConsumedChunk(empty)
            }
        }
        if (held.headRunRemaining() >= size) {
            // The window itself, narrowed: the block cannot keep it, so nothing is sliced. The run is passed after.
            val window = held.headWindow()
            window.setLimit(window.position() + size)
            return try {
                block(window)
            } finally {
                consumeHead(size)
            }
        }
        // The copy is the block's alone and ends with it, so it is a raw pool buffer: no handle to allocate.
        @OptIn(RawPoolApi::class)
        val merged = copyFromHeadInto(pool.acquireRaw(size.bytes), size)
        return try {
            block(merged)
        } finally {
            @OptIn(RawPoolApi::class)
            pool.releaseRaw(merged)
        }
    }

    private fun freeConsumedChunk(buffer: ReadBuffer) {
        // Release consumed chunks. For PooledBuffer, freeNativeMemory() decrements
        // refCount — the buffer is only returned to pool when all slices are also freed.
        (buffer as? PlatformBuffer)?.freeNativeMemory()
    }
}
