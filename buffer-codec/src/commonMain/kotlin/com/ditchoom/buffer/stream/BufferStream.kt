@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.stream

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.blockViewOf
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.acquireKept
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.isPooledChunk
import com.ditchoom.buffer.pool.releaseSegmentsRun
import com.ditchoom.buffer.pool.segmentsAppendChunk
import com.ditchoom.buffer.pool.segmentsAppendShared
import com.ditchoom.buffer.pool.segmentsBegin
import com.ditchoom.buffer.pool.segmentsPinnedShare
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.pool.segmentsRunTotal
import com.ditchoom.buffer.pool.segmentsRunWindow
import com.ditchoom.buffer.rangeFits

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
        while (source.remaining() > 0) {
            val remaining = source.remaining()
            val size = minOf(chunkSize, remaining)
            val isLast = size == remaining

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
     * Takes the next [size] bytes out of the stream as [ByteSegments], with no copy where the stream holds segments: each
     * run shares the memory it came in (a proxy or a broker forwarding a received body hands it on as it arrived). Bytes
     * the stream holds as plain chunks are copied once into the stream's pool. The caller owns the result: write it to a
     * link that takes it over, [ByteSegments.share] it for several, or close it.
     */
    fun readSegments(size: Int): ByteSegments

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

/**
 * A piece arriving while something is held is kept as it is when it pins at most this many bytes of memory for each of
 * its own, and copied into the tail block otherwise. The blocks themselves pin at most this many times what they hold.
 */
private const val MAX_PIN_RATIO = 4L

/** What holding a piece as an object of its own costs besides its capacity: the buffer object and its place in the queue. */
private const val PIECE_OVERHEAD = 64

/** What a chunk that does not report its capacity is taken to pin: a read buffer's usual size. */
private const val UNREPORTED_CAPACITY = 64 * 1024

private const val MIN_BLOCK = 256
private const val MAX_BLOCK = 16384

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
) : StreamProcessor,
    ChunkLane {
    private val chunks = ArrayDeque<ReadBuffer>()
    private val held = SegmentQueue(chunks)
    private var totalAvailable = 0

    /** The block wasteful pieces are copied into: the last chunk while it is this one and has room. */
    private var tailBlock: ReadWriteBuffer = ReadBuffer.EMPTY_BUFFER

    /** Bytes copied into blocks since a piece was last held as it is: the next block is sized from it. */
    private var copiedRun = 0

    /** The memory the held pieces pin (a run's capacity counted once per handle holding it): what the bound is stated over. */
    internal fun heldCapacity(): Int {
        var total = 0
        held.forEachHandle { total += segmentsPinnedShare(it) }
        return total + chunks.sumOf { capacityOf(it) }
    }

    private fun capacityOf(piece: ReadBuffer): Int = (piece as? PlatformBuffer)?.capacity ?: UNREPORTED_CAPACITY

    /** Where the transform's output lands: this processor's own held bytes. */
    private val holding =
        object : SegmentSink {
            override fun append(segments: ByteSegments) = hold(segments)

            override fun release() = releaseHeld()
        }

    /** The single ingress: the transform's stage in front of [holding] (which is itself when there is no transform). */
    private val ingress: SegmentSink = transform.applyTo(holding)

    /** With no transform in front, a chunk goes straight to the chunk deque: the same bytes, without a handle. */
    private val chunksGoStraightIn = transform === StreamTransform.None

    /** The stream's first piece: the head chunk, or the head run's unread bytes. */
    private fun head(): ReadBuffer = if (held.headIsRun()) held.headWindow() else chunks.first()

    /** Reads [n] bytes of the head piece (the caller read them from [head]) and moves past a piece that is used up. */
    private fun consumeHead(n: Int) {
        totalAvailable -= n
        if (held.headIsRun()) {
            held.runConsumed(n)
        } else {
            val chunk = chunks.first()
            chunk.position(chunk.position() + n)
            removeChunkIfEmpty(chunk)
        }
    }

    /** Takes the head chunk out of the deque, keeping the held segments' order right. */
    private fun popChunk(): ReadBuffer {
        val chunk = chunks.removeFirst()
        held.chunkPopped()
        return chunk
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

    override fun appendChunk(chunk: ReadBuffer) {
        if (chunksGoStraightIn) holdChunk(chunk) else ingress.append(byteSegmentsOfChunk(chunk))
    }

    override fun finish() = ingress.finish()

    private fun holdChunk(chunk: ReadBuffer) {
        val size = chunk.remaining()
        when {
            size == 0 -> freeConsumedChunk(chunk)
            keepsAsIs(size, capacityOf(chunk)) -> {
                copiedRun = 0
                chunks.addLast(chunk)
                held.chunkAppended()
                totalAvailable += size
            }
            else -> {
                copyToTail(chunk)
                freeConsumedChunk(chunk)
            }
        }
    }

    private fun hold(segments: ByteSegments) {
        val owned = segments.giveAway()
        val handle = handleOf(owned)
        val runs = segmentsRunTotal(handle)
        if (runs == 0) {
            owned.close()
            return
        }
        val size = owned.size.toIntOrThrow()
        if (keepsAsIs(size, segmentsPinnedShare(handle))) {
            copiedRun = 0
            totalAvailable += size
            held.append(handle)
            return
        }
        for (run in 0 until runs) copyToTail(segmentsRunWindow(handle, run, 0))
        owned.close()
    }

    /**
     * Whether a piece of [size] bytes that pins [pinned] bytes of memory is held as it is, not copied. The first piece
     * after the stream ran dry is: it is read at once, or is the one piece the bound allows on top. Any other is when it
     * pins at most [MAX_PIN_RATIO] times its bytes, counting [PIECE_OVERHEAD] for the object that holds it; one that
     * wastes memory (a few bytes of a large read buffer, or of nothing but an object) is copied, so a peer cannot make
     * the stream hold a read buffer for each few bytes.
     */
    private fun keepsAsIs(
        size: Int,
        pinned: Int,
    ): Boolean = totalAvailable == 0 || pinned + PIECE_OVERHEAD <= size * MAX_PIN_RATIO

    /** Appends [source]'s unread bytes to the tail block, moving to a new block each time one fills. */
    private fun copyToTail(source: ReadBuffer) {
        var left = source.remaining()
        val sourceLimit = source.limit()
        while (left > 0) {
            val target = tailBlockWithRoom(left)
            val readFrom = target.position()
            val end = target.limit()
            val take = minOf(left, target.capacity - end)
            target.position(end)
            target.setLimit(target.capacity)
            source.setLimit(source.position() + take)
            target.write(source)
            source.setLimit(sourceLimit)
            val written = target.position()
            target.setLimit(written)
            target.position(readFrom)
            totalAvailable += take
            copiedRun += take
            left -= take
        }
    }

    /**
     * The last chunk when it is a block of this processor with room, else a new block appended after everything held.
     * A new block holds the piece, or the bytes copied since a piece was last held as it is (up to 16 KiB), so blocks
     * grow while copying goes on and a block cut short by a piece held as it is was never much more than the bytes
     * before it.
     */
    private fun tailBlockWithRoom(want: Int): ReadWriteBuffer {
        val last = chunks.lastOrNull()
        if (last != null && last === tailBlock && held.tailIsChunk() && tailBlock.capacity > tailBlock.limit()) {
            return tailBlock
        }
        val block = acquireKept(pool, maxOf(want, minOf(copiedRun, MAX_BLOCK), MIN_BLOCK))
        block.setLimit(0)
        chunks.addLast(block)
        held.chunkAppended()
        tailBlock = block
        return block
    }

    override fun available(): Int = totalAvailable

    override fun peekByte(offset: Int): Byte {
        require(rangeFits(offset, 1, totalAvailable)) { "Not enough data for a byte at offset $offset, have $totalAvailable" }
        if (held.count != 0) {
            val piece = held.walkTo(offset)
            return piece.get(piece.position() + held.walkIn)
        }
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
        require(rangeFits(offset, Short.SIZE_BYTES, totalAvailable)) { "Not enough data for Short at offset $offset" }

        val chunk = head()
        if (rangeFits(offset, Short.SIZE_BYTES, chunk.remaining()) && chunk.byteOrder == byteOrder) {
            return chunk.getShort(chunk.position() + offset)
        }

        return assembleShort(
            peekByte(offset).toInt() and BYTE_MASK,
            peekByte(offset + 1).toInt() and BYTE_MASK,
        )
    }

    override fun peekInt(offset: Int): Int {
        require(rangeFits(offset, Int.SIZE_BYTES, totalAvailable)) { "Not enough data for Int at offset $offset" }

        val chunk = head()
        if (rangeFits(offset, Int.SIZE_BYTES, chunk.remaining()) && chunk.byteOrder == byteOrder) {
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
        require(rangeFits(offset, Long.SIZE_BYTES, totalAvailable)) { "Not enough data for Long at offset $offset" }

        val chunk = head()
        if (rangeFits(offset, Long.SIZE_BYTES, chunk.remaining()) && chunk.byteOrder == byteOrder) {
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
        if (held.count != 0) return peekBufferHeld(offset, size)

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
            if (patternSize - offset >= Int.SIZE_BYTES) {
                val chunkInt = firstChunk.getInt(chunkPos + offset)
                val patternInt = pattern.getInt(patternPos + offset)
                if (chunkInt != patternInt) {
                    return offset + findMismatchInInt(chunkInt, patternInt)
                }
                offset += Int.SIZE_BYTES
            }

            // Compare 2 bytes using Short
            if (patternSize - offset >= Short.SIZE_BYTES) {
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
        if (held.count != 0) {
            val piece = head()
            val byte = piece.get(piece.position())
            consumeHead(1)
            return byte
        }
        val chunk = chunks.first()
        val byte = chunk.readByte()
        totalAvailable--
        removeChunkIfEmpty(chunk)
        return byte
    }

    override fun readUnsignedByte(): Int = readByte().toInt() and BYTE_MASK

    override fun readShort(): Short {
        require(totalAvailable >= Short.SIZE_BYTES) { "Not enough data for Short" }
        if (held.count != 0) {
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
        if (held.count != 0) {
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
        if (held.count != 0) {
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

    override fun readSegments(size: Int): ByteSegments {
        require(size >= 0) { "size must be non-negative: $size" }
        require(size in 0..totalAvailable) { "Not enough data: need $size, have $totalAvailable" }
        val target = segmentsBegin()
        var remaining = size
        while (remaining > 0) {
            if (held.headIsRun()) {
                val take = minOf(remaining, held.headRunRemaining())
                segmentsAppendShared(target, held.headHandle(), held.headRunIndex(), held.headRunOffset(), take)
                consumeHead(take)
                remaining -= take
            } else {
                val chunk = chunks.first()
                val take = minOf(remaining, chunk.remaining())
                val copy = pool.acquire(take.bytes)
                val limit = chunk.limit()
                chunk.setLimit(chunk.position() + take)
                copy.write(chunk)
                chunk.setLimit(limit)
                chunk.position(chunk.position() - take)
                copy.resetForRead()
                segmentsAppendChunk(target, copy)
                consumeHead(take)
                remaining -= take
            }
        }
        return byteSegmentsOf(target)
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
        require(size in 0..totalAvailable) { "Not enough data: need $size, have $totalAvailable" }
        require(chunks.isNotEmpty() || held.count != 0 || size == 0) { "No chunks available" }
        if (held.count != 0) return readBufferHeld(size)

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

    private var scratch: ReadWriteBuffer? = null
    private var scratchLent = false

    override fun <T> readBufferScoped(
        size: Int,
        block: ReadBuffer.() -> T,
    ): T {
        require(size in 0..totalAvailable) { "Not enough data: need $size, have $totalAvailable" }
        require(chunks.isNotEmpty() || held.count != 0 || size == 0) { "No chunks available" }
        if (held.count != 0) return readBufferScopedHeld(size, block)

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
                lend(chunk, block)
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
                lend(slice, block)
            } finally {
                freeConsumedChunk(slice)
            }
        }

        // Multi-chunk: copy into the stream's own scratch (a pool lease per call is a wrapper that only escape analysis
        // keeps off the heap), pass to block, and keep the scratch for the next straddle. A block that reads again while
        // it holds the scratch gets a pooled buffer of its own.
        val reusing = !scratchLent
        val merged = if (reusing) takeScratch(size) else pool.acquire(size.bytes)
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
        if (!reusing) {
            return try {
                block(merged)
            } finally {
                freeConsumedChunk(merged)
            }
        }
        scratchLent = true
        val view = blockViewOf(merged)
        try {
            return block(view)
        } finally {
            view.finish()
            // The block may have released the stream, which leaves the scratch to its last reader.
            if (scratch === merged) scratchLent = false else pool.release(merged)
        }
    }

    /** The straddle scratch: at least [size] bytes, reset for writing; a bigger need replaces it. */
    private fun takeScratch(size: Int): ReadWriteBuffer {
        var buffer = scratch
        if (buffer == null || buffer.capacity < size) {
            buffer?.let { pool.release(it) }
            buffer = pool.acquire(size.bytes)
            scratch = buffer
        }
        buffer.resetForWrite()
        return buffer
    }

    private fun releaseScratch() {
        if (!scratchLent) scratch?.let { pool.release(it) }
        scratch = null
        scratchLent = false
    }

    /** [bytes] for [block], refused after it, and what the block cut from them too. */
    private inline fun <T> lend(
        bytes: ReadBuffer,
        block: ReadBuffer.() -> T,
    ): T {
        val view = blockViewOf(bytes)
        try {
            return view.block()
        } finally {
            view.finish()
        }
    }

    override fun skip(count: Int) {
        require(count in 0..totalAvailable) { "Not enough data to skip: need $count, have $totalAvailable" }
        var remaining = count
        if (held.count != 0) {
            while (remaining > 0) {
                val inHead = if (held.headIsRun()) held.headRunRemaining() else chunks.first().remaining()
                val toSkip = minOf(remaining, inHead)
                consumeHead(toSkip)
                remaining -= toSkip
            }
            return
        }
        while (remaining > 0 && chunks.isNotEmpty()) {
            val chunk = chunks.first()
            val toSkip = minOf(remaining, chunk.remaining())
            chunk.position(chunk.position() + toSkip)
            remaining -= toSkip
            totalAvailable -= toSkip
            removeChunkIfEmpty(chunk)
        }
    }

    override fun release() = ingress.release()

    private fun releaseHeld() {
        releaseScratch()
        for (chunk in chunks) {
            freeConsumedChunk(chunk)
        }
        chunks.clear()
        held.releaseAll()
        totalAvailable = 0
    }

    private fun removeChunkIfEmpty(chunk: ReadBuffer) {
        if (chunk.remaining() == 0) {
            popChunk()
            freeConsumedChunk(chunk)
        }
    }

    // ---- reads while segments are held: the head is a chunk or a run, and pieces after it are walked

    private fun peekBufferHeld(
        offset: Int,
        size: Int,
    ): ReadBuffer {
        val piece = held.walkTo(offset)
        val inPiece = held.walkIn
        if (piece.remaining() - inPiece >= size) {
            // One piece: a run's slice keeps the run's memory out of the pool until the caller frees it.
            if (held.walkIsRun()) return segmentsRunSlice(held.walkHandle(), held.walkRun(), held.walkRunStart() + inPiece, size)
            return windowSlice(piece, inPiece, size)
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

    private fun windowSlice(
        chunk: ReadBuffer,
        from: Int,
        size: Int,
    ): ReadBuffer {
        val savedPosition = chunk.position()
        val savedLimit = chunk.limit()
        chunk.position(savedPosition + from)
        chunk.setLimit(savedPosition + from + size)
        val slice = chunk.slice()
        chunk.setLimit(savedLimit)
        chunk.position(savedPosition)
        return slice
    }

    private fun readBufferHeld(size: Int): ReadBuffer {
        if (size == 0) {
            val empty = pool.acquire(0.bytes)
            empty.resetForRead()
            return empty
        }
        if (held.headIsRun()) {
            if (held.headRunRemaining() >= size) {
                val slice = segmentsRunSlice(held.headHandle(), held.headRunIndex(), held.headRunOffset(), size)
                consumeHead(size)
                return slice
            }
        } else {
            val chunk = chunks.first()
            if (chunk.remaining() == size) {
                popChunk()
                totalAvailable -= size
                if (chunk.position() == 0) return chunk
                val slice = chunk.slice()
                if (chunk.isPooledChunk()) freeConsumedChunk(chunk)
                return slice
            }
            if (chunk.remaining() > size) {
                val slice = windowSlice(chunk, 0, size)
                chunk.position(chunk.position() + size)
                totalAvailable -= size
                return slice
            }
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
        if (held.headIsRun()) {
            if (held.headRunRemaining() >= size) {
                // The window itself, narrowed: nothing is sliced. The stream is past it already, as in every branch, and a run that is
                // used up goes back after the block.
                val handle = held.headHandle()
                val run = held.headRunIndex()
                val view = held.lendHead(size)
                totalAvailable -= size
                val usedUp = held.runPassed(size)
                return try {
                    block(view)
                } finally {
                    held.lendingOver(view)
                    if (usedUp) releaseSegmentsRun(handle, run)
                }
            }
        } else {
            val chunk = chunks.first()
            if (chunk.remaining() == size) {
                popChunk()
                totalAvailable -= size
                return try {
                    lend(chunk, block)
                } finally {
                    freeConsumedChunk(chunk)
                }
            }
            if (chunk.remaining() > size) {
                val slice = windowSlice(chunk, 0, size)
                chunk.position(chunk.position() + size)
                totalAvailable -= size
                return try {
                    lend(slice, block)
                } finally {
                    freeConsumedChunk(slice)
                }
            }
        }
        // The copy is the block's alone and ends with it, so it is a raw pool buffer: no handle to allocate.
        @OptIn(RawPoolApi::class)
        val merged = copyFromHeadInto(pool.acquireRaw(size.bytes), size)
        return try {
            lend(merged, block)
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
