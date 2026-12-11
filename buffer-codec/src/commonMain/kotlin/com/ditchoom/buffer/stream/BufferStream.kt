package com.ditchoom.buffer.stream

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.isPooledChunk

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
 */
interface StreamProcessor {
    /**
     * Appends a chunk to the processor.
     * The processor takes ownership and will free buffers when consumed.
     */
    fun append(chunk: ReadBuffer)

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
    fun finish() {}

    /**
     * Releases all resources. Call when done processing.
     * Implicitly calls [finish] if not already called.
     */
    fun release()

    companion object {
        fun create(
            pool: BufferPool,
            byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
        ): StreamProcessor = DefaultStreamProcessor(pool, byteOrder)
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
) : StreamProcessor {
    private val chunks = ArrayDeque<ReadBuffer>()
    private var totalAvailable = 0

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

    override fun append(chunk: ReadBuffer) {
        if (chunk.remaining() > 0) {
            chunks.addLast(chunk)
            totalAvailable += chunk.remaining()
        }
    }

    override fun available(): Int = totalAvailable

    override fun peekByte(offset: Int): Byte {
        require(totalAvailable > offset) { "Not enough data: need ${offset + 1}, have $totalAvailable" }
        // An index loop: `for (chunk in chunks)` allocates an iterator on every peek.
        var remaining = offset
        var index = 0
        while (index < chunks.size) {
            val chunk = chunks[index]
            if (remaining < chunk.remaining()) {
                return chunk.get(chunk.position() + remaining)
            }
            remaining -= chunk.remaining()
            index++
        }
        throw IllegalStateException("Unexpected end of data")
    }

    override fun peekShort(offset: Int): Short {
        require(totalAvailable >= offset + Short.SIZE_BYTES) { "Not enough data for Short at offset $offset" }

        val chunk = chunks.first()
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

        val chunk = chunks.first()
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

        val chunk = chunks.first()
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

        var startChunkIndex = 0
        var startInChunk = 0
        var skipRemaining = offset
        var scan = 0
        while (scan < chunks.size) {
            val chunk = chunks[scan]
            if (skipRemaining < chunk.remaining()) {
                startChunkIndex = scan
                startInChunk = skipRemaining
                break
            }
            skipRemaining -= chunk.remaining()
            scan++
        }

        val firstChunk = chunks[startChunkIndex]
        val firstAvailable = firstChunk.remaining() - startInChunk

        if (firstAvailable >= size) {
            val absStart = firstChunk.position() + startInChunk
            val savedPosition = firstChunk.position()
            val savedLimit = firstChunk.limit()
            firstChunk.position(absStart)
            firstChunk.setLimit(absStart + size)
            val slice = firstChunk.slice()
            firstChunk.setLimit(savedLimit)
            firstChunk.position(savedPosition)
            return slice
        }

        val merged = pool.acquire(size.bytes)
        var copied = 0
        var index = startChunkIndex
        var inChunk = startInChunk
        while (copied < size) {
            val chunk = chunks[index]
            val srcStart = chunk.position() + inChunk
            val srcLen = minOf(size - copied, chunk.remaining() - inChunk)
            val savedPosition = chunk.position()
            val savedLimit = chunk.limit()
            chunk.position(srcStart)
            chunk.setLimit(srcStart + srcLen)
            merged.write(chunk)
            chunk.setLimit(savedLimit)
            chunk.position(savedPosition)
            copied += srcLen
            index++
            inChunk = 0
        }
        merged.resetForRead()
        return merged
    }

    override fun peekMismatch(pattern: ReadBuffer): Int {
        val patternSize = pattern.remaining()
        if (totalAvailable < patternSize) return minOf(totalAvailable, patternSize)
        if (patternSize == 0) return -1

        val patternPos = pattern.position()
        val firstChunk = chunks.first()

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
        val chunk = chunks.first()
        val byte = chunk.readByte()
        totalAvailable--
        removeChunkIfEmpty(chunk)
        return byte
    }

    override fun readUnsignedByte(): Int = readByte().toInt() and BYTE_MASK

    override fun readShort(): Short {
        require(totalAvailable >= Short.SIZE_BYTES) { "Not enough data for Short" }
        val chunk = chunks.first()
        if (chunk.remaining() >= Short.SIZE_BYTES && chunk.byteOrder == byteOrder) {
            val value = chunk.readShort()
            totalAvailable -= Short.SIZE_BYTES
            removeChunkIfEmpty(chunk)
            return value
        }
        return assembleShort(
            readByte().toInt() and BYTE_MASK,
            readByte().toInt() and BYTE_MASK,
        )
    }

    override fun readInt(): Int {
        require(totalAvailable >= Int.SIZE_BYTES) { "Not enough data for Int" }
        val chunk = chunks.first()
        if (chunk.remaining() >= Int.SIZE_BYTES && chunk.byteOrder == byteOrder) {
            val value = chunk.readInt()
            totalAvailable -= Int.SIZE_BYTES
            removeChunkIfEmpty(chunk)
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
        val chunk = chunks.first()
        if (chunk.remaining() >= Long.SIZE_BYTES && chunk.byteOrder == byteOrder) {
            val value = chunk.readLong()
            totalAvailable -= Long.SIZE_BYTES
            removeChunkIfEmpty(chunk)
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
    override fun readBuffer(size: Int): ReadBuffer {
        require(totalAvailable >= size) { "Not enough data: need $size, have $totalAvailable" }
        require(chunks.isNotEmpty() || size == 0) { "No chunks available" }

        val chunk = chunks.firstOrNull()
        if (chunk == null || size == 0) {
            // Empty read - return empty slice from pool
            val empty = pool.acquire(0.bytes)
            empty.resetForRead()
            return empty
        }
        if (chunk.remaining() == size) {
            chunks.removeFirst()
            totalAvailable -= size
            // If position > 0, the chunk may contain framing bytes (e.g. WebSocket headers)
            // before the current position. Slice to ensure position 0 = start of payload,
            // so resetForRead() can't expose those bytes to the caller.
            if (chunk.position() == 0) {
                return chunk // already clean — zero-copy transfer, caller frees it
            }
            val slice = chunk.slice()
            // The chunk was just removed from the deque, so its original reference must be
            // released. For a PooledBuffer, slice() bumped the refcount, so the returned slice
            // keeps the backing alive until the caller frees it; without this release the
            // pooled buffer's refcount is stuck above zero and it never returns to the pool —
            // a per-frame direct-memory leak (the Autobahn cat-12 OOM). A non-pooled slice
            // aliases the parent's storage and is freed through the slice itself, so releasing
            // the parent there would free memory the slice still points at — only pooled
            // parents are released here.
            if (chunk.isPooledChunk()) freeConsumedChunk(chunk)
            return slice
        }
        if (chunk.remaining() > size) {
            // Data is contiguous, return a slice
            val oldLimit = chunk.limit()
            chunk.setLimit(chunk.position() + size)
            val slice = chunk.slice()
            chunk.setLimit(oldLimit)
            chunk.position(chunk.position() + size)
            totalAvailable -= size
            return slice
        }

        // Data spans multiple chunks, need to copy
        val merged = pool.acquire(size.bytes)
        var remaining = size
        while (remaining > 0 && chunks.isNotEmpty()) {
            val currentChunk = chunks.first()
            val toCopy = minOf(remaining, currentChunk.remaining())

            // Copy using bulk operation when possible
            val oldLimit = currentChunk.limit()
            currentChunk.setLimit(currentChunk.position() + toCopy)
            merged.write(currentChunk)
            currentChunk.setLimit(oldLimit)

            remaining -= toCopy
            totalAvailable -= toCopy
            removeChunkIfEmpty(currentChunk)
        }
        merged.resetForRead()
        return merged
    }

    override fun <T> readBufferScoped(
        size: Int,
        block: ReadBuffer.() -> T,
    ): T {
        require(totalAvailable >= size) { "Not enough data: need $size, have $totalAvailable" }
        require(chunks.isNotEmpty() || size == 0) { "No chunks available" }

        val chunk = chunks.firstOrNull()
        if (chunk == null || size == 0) {
            val empty = pool.acquire(0.bytes)
            empty.resetForRead()
            return try {
                block(empty)
            } finally {
                freeConsumedChunk(empty)
            }
        }
        if (chunk.remaining() == size) {
            // Exact match: remove chunk, pass to block, then free
            chunks.removeFirst()
            totalAvailable -= size
            return try {
                block(chunk)
            } finally {
                freeConsumedChunk(chunk)
            }
        }
        if (chunk.remaining() > size) {
            // Partial: slice without removing chunk (chunk stays in deque). The slice still
            // holds a refCount on a pooled chunk — release it after the block, or the chunk
            // can never return to the pool even once fully drained.
            val oldLimit = chunk.limit()
            chunk.setLimit(chunk.position() + size)
            val slice = chunk.slice()
            chunk.setLimit(oldLimit)
            chunk.position(chunk.position() + size)
            totalAvailable -= size
            return try {
                block(slice)
            } finally {
                freeConsumedChunk(slice)
            }
        }

        // Multi-chunk: copy into pooled buffer, pass to block, then free
        val merged = pool.acquire(size.bytes)
        var remaining = size
        while (remaining > 0 && chunks.isNotEmpty()) {
            val currentChunk = chunks.first()
            val toCopy = minOf(remaining, currentChunk.remaining())
            val oldLimit = currentChunk.limit()
            currentChunk.setLimit(currentChunk.position() + toCopy)
            merged.write(currentChunk)
            currentChunk.setLimit(oldLimit)
            remaining -= toCopy
            totalAvailable -= toCopy
            removeChunkIfEmpty(currentChunk)
        }
        merged.resetForRead()
        return try {
            block(merged)
        } finally {
            freeConsumedChunk(merged)
        }
    }

    override fun skip(count: Int) {
        require(totalAvailable >= count) { "Not enough data to skip: need $count, have $totalAvailable" }
        var remaining = count
        while (remaining > 0 && chunks.isNotEmpty()) {
            val chunk = chunks.first()
            val toSkip = minOf(remaining, chunk.remaining())
            chunk.position(chunk.position() + toSkip)
            remaining -= toSkip
            totalAvailable -= toSkip
            removeChunkIfEmpty(chunk)
        }
    }

    override fun release() {
        for (chunk in chunks) {
            freeConsumedChunk(chunk)
        }
        chunks.clear()
        totalAvailable = 0
    }

    private fun removeChunkIfEmpty(chunk: ReadBuffer) {
        if (chunk.remaining() == 0) {
            chunks.removeFirst()
            freeConsumedChunk(chunk)
        }
    }

    private fun freeConsumedChunk(buffer: ReadBuffer) {
        // Release consumed chunks. For PooledBuffer, freeNativeMemory() decrements
        // refCount — the buffer is only returned to pool when all slices are also freed.
        (buffer as? PlatformBuffer)?.freeNativeMemory()
    }
}
