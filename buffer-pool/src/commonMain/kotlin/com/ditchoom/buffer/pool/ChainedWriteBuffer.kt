package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ChainTextSink
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.TextSinks
import com.ditchoom.buffer.UnsafeMemory
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.managedMemoryAccess
import com.ditchoom.buffer.nativeMemoryAccess
import com.ditchoom.buffer.rangeFits
import com.ditchoom.buffer.reverseBytes
import kotlin.jvm.JvmInline

/**
 * The `compactBelow` for a value that will be held: a queue of encoded messages awaiting an ack. Up to this many bytes
 * a value is copied once, at seal, into a buffer of its own size, so holding it costs its size and not a pool run.
 * A value that is sent at once is not compacted (the copy would be pure cost): the default `compactBelow` is zero.
 */
val HELD_COMPACT_BELOW: ByteCount = 4.KiB

/**
 * A [WriteBuffer] over fixed-size links acquired from [pool], for a value whose size is not known
 * until it has been encoded.
 *
 * - A primitive that does not fit the current link starts the next one; the link simply ends a
 *   few bytes short. UTF-8 text resumes in the next link where the last whole code point stopped,
 *   with no sizing pass and no substring.
 * - A length prefix is written after its body: [reserve] leaves a gap of the widest encoding,
 *   [settle] writes the real one flush against the body. At the front of a link the gap becomes
 *   headroom; inside a link the bytes after it are moved back to close it (up to
 *   [gapCloseLimit] bytes, otherwise the link is split). Prefixes nest, innermost settled first.
 * - [seal] ends the value: [ChainSeal.Fits] carries the links as a [ByteSegments] the caller owns (the chain is then
 *   empty and writable again), or [ChainSeal.TooLarge] when more than [maxBytes] were written (the excess is counted,
 *   not kept, and the chain is empty again).
 * - [release] abandons an unsealed value: every link goes back to [pool] exactly once and the chain is writable again.
 *
 * [pool] defaults to [BufferPool.io], so sealed bytes sit in memory every transport can hand to the OS.
 *
 * One owner, one writer.
 */

@OptIn(InternalBufferApi::class)
@Suppress("TooManyFunctions", "LargeClass") // the member count is WriteBuffer's, not a design choice
class ChainedWriteBuffer(
    private val pool: BufferPool = BufferPool.io,
    override val byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
    val maxBytes: ByteCount = Int.MAX_VALUE.bytes,
    /**
     * A value of at most this many bytes that sits in pool runs at least twice its size is copied once, at [seal], into
     * one buffer of exactly its size and the runs go back at once, so a held small value costs about its own size and not
     * a whole run (see [HELD_COMPACT_BELOW]). The default, zero, keeps every value in its runs.
     */
    private val compactBelow: ByteCount = ByteCount.ZERO,
) : WriteBuffer {
    init {
        // The text extensions reach a chain only through this, so a program that never builds one never links it.
        TextSinks.chain = ChainText
    }

    // The bound against Int cursors. A position cannot exceed Int.MAX_VALUE, so clamping loses nothing.
    private val maxBytesInt = maxBytes.toIntClamped()

    // Links in order: pooled chunks this chain owns, or slices of borrowed buffers ([linkBorrowed]).
    private val pooledKind = RunKind.Pooled(pool)

    private val links = ArrayList<ReadBuffer>()

    // Which links are borrowed slices; every other link is a raw chunk this chain owns and returns.
    private var borrowed = BooleanArray(INITIAL_SEGMENTS)
    private val noChunk = BufferFactory.managed().allocate(0.bytes)
    private var current: PlatformBuffer = noChunk
    private var currentLink = -1

    // The tail link; `current` is it except while a seek-back patch writes through `stage` or a
    // prefix settles into a gap of an earlier link.
    private var tail: PlatformBuffer = noChunk
    private val stage = BufferFactory.managed().allocate(Long.SIZE_BYTES.bytes)

    // The write cursor: bytes go to `current` at [pos, end). The links' own nio position and limit
    // are set only for a bulk copy and the hand-out. While patching or settling a prefix, the
    // cursor is the stage's or the gap's, and the tail's own cursor waits in savedTailPos.
    private var pos = 0
    private var end = 0
    private var savedTailPos = 0
    private var prefixStart = 0
    private var patchAt = 0
    private var patchEnd = 0
    private var swap = false
    private var phase = Phase.Writing

    // How text and gap moves reach `current`'s bytes, resolved once per link.
    private var sink = Sink.Generic
    private var sinkArray = EMPTY
    private var sinkArrayOffset = 0
    private var sinkAddress = 0L
    private var addressesReadable = UnsafeMemory.isSupported

    // How bytes reach a native link: chosen per runtime by measurement (see NativeLinkWrites).
    internal var nativeWrites: NativeLinkWrites = runtimeNativeLinkWrites

    // Text bound for a native link under NativeLinkWrites.Staged is encoded here, then copied in bulk.
    private val textStage = BufferFactory.managed().allocate(TEXT_STAGE_BYTES.bytes)
    private val textStageAccess = checkNotNull(textStage.managedMemoryAccess) { "a managed buffer has an array" }
    private val textStageArray = textStageAccess.backingArray
    private val textStageOffset = textStageAccess.arrayOffset

    // Text is encoded from here, a window at a time (see writeUtf8Substituting).
    private val chars = CharArray(TEXT_WINDOW_CHARS)

    // Past maxBytes, bytes are counted into this one reused link and never handed out.
    private var discardLink = -1

    // Segment k is [segStart[k], segEnd[k]) of links[segLink[k]]; the last is the tail, whose end
    // is the cursor while it is written. Gaps lie between segments.
    private var segLink = IntArray(INITIAL_SEGMENTS)
    private var segStart = IntArray(INITIAL_SEGMENTS)
    private var segEnd = IntArray(INITIAL_SEGMENTS)

    private var segments: Int = 0

    // Bytes in every segment before the tail.
    private var closedBytes = 0

    // Open prefix slots, innermost last: the segment that starts at the gap's end, the gap's end,
    // its width, and the chain position the body started at.
    private var slotSegment = IntArray(INITIAL_SLOTS)
    private var slotGapEnd = IntArray(INITIAL_SLOTS)
    private var slotMax = IntArray(INITIAL_SLOTS)
    private var slotOffset = IntArray(INITIAL_SLOTS)
    private var depth = 0

    /** Largest move [settle] makes to close a gap inside a link; above it the link is split. */
    internal var gapCloseLimit = DEFAULT_GAP_CLOSE_LIMIT

    /** The chain's end; while seeked back, the patch position; while settling, bytes in the prefix. */
    override fun position(): Int =
        when (phase) {
            Phase.Patching -> patchAt + pos
            Phase.Prefix -> pos - prefixStart
            Phase.Writing -> valueEnd()
        }

    // The tail's write index, wherever the cursor is lent.
    private fun tailPos(): Int =
        when (phase) {
            Phase.Patching, Phase.Prefix -> savedTailPos
            Phase.Writing -> pos
        }

    private fun valueEnd(): Int = if (segments == 0) 0 else closedBytes + tailPos() - segStart[segments - 1]

    /**
     * Seeks back to overwrite bytes already written (a fixed-width back-patch); writes then
     * overwrite and may not pass the end. Seeking to the end resumes appending. Past the end is a
     * [com.ditchoom.buffer.BufferOverflowException]; a negative position an [IllegalArgumentException].
     */
    @Suppress("ThrowsCount") // mid-prefix, negative, past the end: three distinct refusals
    override fun position(newPosition: Int) {
        when (phase) {
            Phase.Prefix -> throw ChainStateException.NotAtEnd(valueEnd(), valueEnd())
            Phase.Writing, Phase.Patching -> Unit
        }
        val end = if (phase == Phase.Patching) patchEnd else valueEnd()
        if (phase == Phase.Patching) flushStage()
        when {
            newPosition == end -> if (phase == Phase.Patching) endPatch()
            newPosition < 0 -> throw IllegalArgumentException("negative position $newPosition")
            newPosition > end -> throw BufferOverflowException("position $newPosition is past the end $end")
            else -> {
                if (phase == Phase.Writing) {
                    patchEnd = end
                    savedTailPos = pos
                    phase = Phase.Patching
                    current = stage
                    swap = stage.byteOrder != byteOrder
                    resolveSink(stage)
                    pos = 0
                    this.end = stage.capacity
                }
                patchAt = newPosition
            }
        }
    }

    private fun flushStage() {
        for (i in 0 until pos) setWritten(patchAt + i, stage[i])
        patchAt += pos
        pos = 0
    }

    private fun endPatch() {
        phase = Phase.Writing
        useChunk(tail, currentLink, savedTailPos)
    }

    /** [maxBytes]: writes past it are counted and reported by [seal], not thrown. */
    override fun limit(): Int = maxBytesInt

    override fun setLimit(limit: Int) {
        if (limit != maxBytesInt) throw UnsupportedOperationException("the chain's bound is fixed at construction")
    }

    /**
     * Ends the value. [ChainSeal.Fits]: the runs move into the returned [ByteSegments] and the chain is empty and
     * writable again. [ChainSeal.TooLarge]: nothing is kept, and the chain is empty and writable again.
     */
    fun seal(): ChainSeal {
        val handle = sealHandle()
        return if (handle >= 0L) {
            ChainSeal.Fits(ByteSegments(handle))
        } else {
            ChainSeal.TooLarge(-handle.toInt(), maxBytesInt)
        }
    }

    /**
     * [seal] without a result object, for a caller that must not allocate: the handle of the [ByteSegments] (never
     * negative), or, when more than [maxBytes] were written, the negative of the bytes written (the excess was counted,
     * not kept, and every link is back in the pool). Either way the chain is empty and writable again.
     */
    @InternalBufferApi
    fun sealHandle(): Long {
        if (depth != 0) throw ChainStateException.PrefixOpen(depth)
        if (phase == Phase.Patching) position(patchEnd)
        val written = position()
        if (written > maxBytesInt) {
            release()
            return -written.toLong()
        }
        if (segments > 0) segEnd[segments - 1] = pos
        val slot = SegmentTable.beginSlot()
        if (shouldCompact(written) && compactInto(slot, written)) {
            release()
            return SegmentTable.handleOf(slot)
        }
        for (i in links.indices) {
            val link = links[i]
            if (borrowed[i]) {
                slot.link(link, DropReference)
            } else {
                (link as PlatformBuffer).setLimit(link.capacity)
                slot.link(link, pooledKind)
            }
        }
        var k = nextNonEmpty(0)
        while (k < segments) {
            val runEnd = runEndFrom(k)
            slot.run(slot.linkObjs[segLink[k]]!!, segStart[k], segEnd[runEnd - 1])
            k = nextNonEmpty(runEnd)
        }
        links.clear() // the runs have moved: the chain no longer holds them
        clearState()
        return SegmentTable.handleOf(slot)
    }

    // Worth a copy when the value is small, every run is this chain's own, and the pool has a class that is a good deal
    // smaller than the runs the value sits in.
    private fun shouldCompact(written: Int): Boolean {
        if (written == 0 || written > compactBelow.toIntClamped() || pool !is IoBufferPool) return false
        var capacity = 0L
        for (i in links.indices) {
            if (borrowed[i]) return false
            capacity += (links[i] as PlatformBuffer).capacity
        }
        return capacity >= 2L * written
    }

    // Copies the value's runs, in order, into one run of the smallest class that holds it, and makes that the handle's
    // only link. False (nothing changed) when the pool has no class that large.
    private fun compactInto(
        slot: SegSlot,
        written: Int,
    ): Boolean {
        val copy = (pool as IoBufferPool).takeSmall(written) ?: return false
        var k = nextNonEmpty(0)
        while (k < segments) {
            val link = links[segLink[k]] as PlatformBuffer
            link.setLimit(link.capacity)
            link.position(segStart[k])
            link.setLimit(segEnd[k])
            copy.write(link)
            k = nextNonEmpty(k + 1)
        }
        copy.setLimit(copy.capacity) // a link is held whole; the run is its first [written] bytes
        slot.run(slot.addLink(copy, pooledKind), 0, written)
        return true
    }

    /** Empties the chain, keeping its first link for the next value and returning the rest. */
    override fun resetForWrite() {
        if (links.isEmpty() || borrowed[0] || discardLink == 0) {
            release()
            return
        }
        while (links.size > 1) free(links.size - 1)
        clearState()
        useChunk(links[0] as PlatformBuffer, 0, 0)
        openSegment(0, 0)
    }

    /** Returns every link to the pool once. The chain is writable again; the next write acquires. */
    fun release() {
        while (links.isNotEmpty()) free(links.size - 1)
        clearState()
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        if (pos >= end) advance()
        put(pos, byte.toInt())
        pos++
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        if (end - pos < Short.SIZE_BYTES) advance()
        if (sink.delegatesNumbers) return delegate { it.writeShort(if (swap) short.reverseBytes() else short) }
        putNumber(short.toLong(), Short.SIZE_BYTES)
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        if (end - pos < Int.SIZE_BYTES) advance()
        if (sink.delegatesNumbers) return delegate { it.writeInt(if (swap) int.reverseBytes() else int) }
        putNumber(int.toLong(), Int.SIZE_BYTES)
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        if (end - pos < Long.SIZE_BYTES) advance()
        if (sink.delegatesNumbers) return delegate { it.writeLong(if (swap) long.reverseBytes() else long) }
        putNumber(long, Long.SIZE_BYTES)
        return this
    }

    // The low [size] bytes of [value] at the cursor, in the chain's byte order.
    private fun putNumber(
        value: Long,
        size: Int,
    ) {
        val at = pos
        if (byteOrder == ByteOrder.BIG_ENDIAN) {
            for (i in 0 until size) put(at + i, (value shr ((size - 1 - i) * Byte.SIZE_BITS)).toInt())
        } else {
            for (i in 0 until size) put(at + i, (value shr (i * Byte.SIZE_BITS)).toInt())
        }
        pos = at + size
    }

    // One byte at index [at] of `current`, through the sink resolved for it.
    private fun put(
        at: Int,
        value: Int,
    ) {
        when (sink) {
            Sink.Array -> sinkArray[sinkArrayOffset + at] = value.toByte()
            Sink.Address -> UnsafeMemory.putByte(sinkAddress + at, value.toByte())
            Sink.Generic, Sink.Staged -> current[at] = value.toByte()
        }
    }

    // A write `current` makes itself from the cursor (its limit is its capacity), then the cursor moves past it.
    private inline fun delegate(write: (PlatformBuffer) -> Unit): WriteBuffer {
        current.position(pos)
        write(current)
        pos = current.position()
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        var from = offset
        var left = length
        while (left > 0) {
            if (pos >= end) advance()
            val n = minOf(left, end - pos)
            delegate { it.writeBytes(bytes, from, n) }
            from += n
            left -= n
        }
        return this
    }

    /** Copies [buffer]'s remaining bytes link by link; its limit is restored afterwards. */
    override fun write(buffer: ReadBuffer) {
        val limit = buffer.limit()
        try {
            while (buffer.position() < limit) {
                if (pos >= end) advance()
                buffer.setLimit(minOf(limit, buffer.position() + end - pos))
                delegate { it.write(buffer) }
            }
        } finally {
            buffer.setLimit(limit)
        }
    }

    /**
     * Links [buffer]'s remaining bytes without copying and consumes them; writing continues in
     * the current link after it. The caller must keep [buffer]'s memory unchanged until [release].
     * Internal: whether borrowed links become public is undecided (owner question).
     */
    internal fun linkBorrowed(buffer: ReadBuffer) {
        val length = buffer.remaining()
        if (length == 0) return
        refuseUnlessWriting()
        if (segments == 0) advance()
        if (!rangeFits(position(), length, maxBytesInt) || discardLink >= 0) {
            closedBytes += length // counted, not kept: the value is already too large
            buffer.position(buffer.limit())
            return
        }
        val view = buffer.slice()
        buffer.position(buffer.limit())
        val resumeAt = pos
        closeTail()
        addLink(view, isBorrowed = true)
        openSegment(links.size - 1, 0)
        segEnd[segments - 1] = length
        closedBytes += length
        openSegment(currentLink, resumeAt)
    }

    @Suppress("ThrowsCount") // out of range, borrowed, mid-prefix: three distinct refusals
    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        if (phase == Phase.Patching) flushStage()
        setWritten(index, byte)
        return this
    }

    private fun setWritten(
        index: Int,
        byte: Byte,
    ) {
        if (index !in 0 until valueEnd()) throw IndexOutOfBoundsException("index $index outside 0 until ${valueEnd()}")
        var offset = index
        for (k in 0 until segments) {
            val length = endOf(k) - segStart[k]
            if (offset < length) {
                val link = links[segLink[k]]
                if (borrowed[segLink[k]]) throw UnsupportedOperationException("a borrowed link is read-only")
                (link as PlatformBuffer)[segStart[k] + offset] = byte
                return
            }
            offset -= length
        }
        error("unreachable: index is below position()")
    }

    override fun fill(value: Byte): WriteBuffer = throw UnsupportedOperationException(NO_FILL)

    // ===== Prefixes =====

    /**
     * Leaves a gap of [maxWidth] bytes for a prefix [settle] writes later; the bytes written after
     * this call are the body [bytesAfter] measures. The gap never spans two links.
     */
    @Suppress("ThrowsCount") // seeked back, too wide, no link wide enough
    fun reserve(maxWidth: Int): PrefixSlot {
        refuseUnlessWriting()
        if (maxWidth < 1) throw ChainStateException.PrefixTooLarge(maxWidth, 1)
        if (end - pos < maxWidth) advance()
        if (end - pos < maxWidth) throw ChainStateException.PrefixTooLarge(maxWidth, end - pos)
        val gapStart = pos
        val gapEnd = gapStart + maxWidth
        val tail = segments - 1
        val bodyOffset = closedBytes + gapStart - segStart[tail]
        // Nothing written to the tail since its start: the gap becomes headroom, or, when the
        // innermost open gap ends right here, stacks on it in the same segment.
        val tailEmpty = segStart[tail] == gapStart
        val noGapInTheWay = depth == 0 || slotSegment[depth - 1] != tail || slotGapEnd[depth - 1] == gapStart
        if (tailEmpty && noGapInTheWay) {
            segStart[tail] = gapEnd
        } else {
            closeTail()
            openSegment(segLink[tail], gapEnd)
        }
        pos = gapEnd
        if (depth == slotSegment.size) growSlots()
        slotSegment[depth] = segments - 1
        slotGapEnd[depth] = gapEnd
        slotMax[depth] = maxWidth
        slotOffset[depth] = bodyOffset
        return PrefixSlot(depth++)
    }

    /** Bytes written since [slot] was reserved, including inner prefixes already settled. */
    fun bytesAfter(slot: PrefixSlot): Int {
        if (slot.depth >= depth) throw ChainStateException.PrefixOutOfOrder(slot.depth, depth - 1)
        return position() - slotOffset[slot.depth]
    }

    /**
     * Writes exactly [width] prefix bytes with [write], flush against the body of [slot], which
     * must be the innermost open slot. [write] receives this chain with its cursor bounded to the
     * prefix: writing past [width] bytes is a [ChainStateException.PrefixOverrun], and the slot
     * stays open after any failure.
     */
    inline fun settle(
        slot: PrefixSlot,
        width: Int,
        write: (WriteBuffer) -> Unit,
    ) {
        openPrefix(slot, width)
        try {
            write(this)
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            closePrefix()
            throw failure
        }
        commitPrefix(slot, width)
    }

    @Suppress("ThrowsCount") // seeked back, out of order, too wide
    @PublishedApi
    internal fun openPrefix(
        slot: PrefixSlot,
        width: Int,
    ) {
        val d = slot.depth
        refuseUnlessWriting()
        if (d != depth - 1) throw ChainStateException.PrefixOutOfOrder(d, depth - 1)
        if (width < 0 || width > slotMax[d]) throw ChainStateException.PrefixTooLarge(width, slotMax[d])
        val link = segLink[slotSegment[d]]
        savedTailPos = pos
        phase = Phase.Prefix
        if (link != currentLink) {
            current = links[link] as PlatformBuffer
            current.setLimit(current.capacity)
            resolveSink(current)
        }
        prefixStart = slotGapEnd[d] - width
        pos = prefixStart
        end = slotGapEnd[d]
    }

    @PublishedApi
    internal fun commitPrefix(
        slot: PrefixSlot,
        width: Int,
    ) {
        val written = pos - prefixStart
        closePrefix()
        if (written != width) throw ChainStateException.PrefixLengthMismatch(width, written)
        val d = slot.depth
        val s = slotSegment[d]
        val gapEnd = slotGapEnd[d]
        segStart[s] = gapEnd - width
        if (s != segments - 1) closedBytes += width
        depth--
        val gapStart = gapEnd - slotMax[d]
        if (d > 0 && slotSegment[d - 1] == s && slotGapEnd[d - 1] == gapStart) {
            // Stacked on the next gap out: the unused bytes join that gap, nothing moves.
            slotGapEnd[d - 1] = gapEnd - width
            slotMax[d - 1] += slotMax[d] - width
        } else {
            closeGap(s, gapStart, gapEnd - width)
        }
    }

    /** Returns the cursor from a prefix to the tail; the slot stays open. */
    @PublishedApi
    internal fun closePrefix() {
        phase = Phase.Writing
        if (current !== tail) useChunk(tail, currentLink, savedTailPos) else restoreTailCursor()
    }

    private fun restoreTailCursor() {
        pos = savedTailPos
        end = tail.capacity
    }

    @Suppress("ThrowsCount") // patching, settling: two distinct refusals
    private fun refuseUnlessWriting() {
        when (phase) {
            Phase.Writing -> Unit
            Phase.Patching -> throw ChainStateException.NotAtEnd(patchAt + pos, patchEnd)
            Phase.Prefix -> throw ChainStateException.NotAtEnd(valueEnd(), valueEnd())
        }
    }

    // Closes the unused part of a settled gap inside a link by moving whichever side of it is
    // smaller: the run of bytes right before it forward, or the bytes after it in this link back.
    // Moving the run before forward grows an open outer gap instead, so nested prefixes collapse
    // into the outermost headroom without touching the body. A gap at the front of its link is
    // headroom already; a move larger than gapCloseLimit leaves the link split.
    @Suppress("ReturnCount") // each early return is one reason the gap stays
    private fun closeGap(
        s: Int,
        gapStart: Int,
        prefixStart: Int,
    ) {
        val delta = prefixStart - gapStart
        if (delta == 0 || s == 0) return
        val link = segLink[s]
        if (segLink[s - 1] != link || segEnd[s - 1] != gapStart) return
        var first = s - 1
        while (first > 0 && segLink[first - 1] == link && segEnd[first - 1] == segStart[first]) first--
        var last = s
        while (last + 1 < segments && segLink[last + 1] == link) last++
        val before = gapStart - segStart[first]
        val after = endOf(last) - prefixStart
        if (minOf(before, after) > gapCloseLimit) return
        val chunk = links[link] as PlatformBuffer
        if (before <= after) moveRunForward(chunk, first, s, delta) else moveRestBack(chunk, s, last, delta)
    }

    // Segments [first, s) move forward by delta; the open gap ending where they start gets wider.
    private fun moveRunForward(
        chunk: PlatformBuffer,
        first: Int,
        s: Int,
        delta: Int,
    ) {
        moveBytes(chunk, segStart[first], segEnd[s - 1], delta)
        for (d in 0 until depth) {
            // Only the gap the run starts at grows; gaps stacked beneath it stay where they are.
            if (slotSegment[d] == first && slotGapEnd[d] == segStart[first]) {
                slotGapEnd[d] += delta
                slotMax[d] += delta
            }
        }
        for (k in first until s) {
            segStart[k] += delta
            segEnd[k] += delta
        }
    }

    // Segments [s, last] move back by delta; if the last is the tail, so does the write position.
    private fun moveRestBack(
        chunk: PlatformBuffer,
        s: Int,
        last: Int,
        delta: Int,
    ) {
        moveBytes(chunk, segStart[s], endOf(last), -delta)
        for (k in s..last) {
            segStart[k] -= delta
            if (k != segments - 1) segEnd[k] -= delta
        }
        if (last == segments - 1) pos -= delta
    }

    // Moves bytes [from, to) of chunk by shift, overlap-safe.
    private fun moveBytes(
        chunk: PlatformBuffer,
        from: Int,
        to: Int,
        shift: Int,
    ) {
        if (from == to) return
        val managed = chunk.managedMemoryAccess
        if (managed != null) {
            val a = managed.backingArray
            val o = managed.arrayOffset
            a.copyInto(a, o + from + shift, o + from, o + to)
        } else if (shift > 0) {
            for (i in to - 1 downTo from) chunk[i + shift] = chunk[i]
        } else {
            for (i in from until to) chunk[i + shift] = chunk[i]
        }
    }

    // ===== Internals =====

    private enum class Phase { Writing, Patching, Prefix }

    // Array: the link's backing array. Address: its native memory, a byte per Unsafe store.
    // Generic: the link's own indexed set. Staged: as Generic, but text goes through textStage.
    private enum class Sink(
        val delegatesNumbers: Boolean,
    ) {
        Array(false),
        Address(false),
        Generic(true),
        Staged(true),
    }

    private fun endOf(k: Int): Int = if (k == segments - 1) tailPos() else segEnd[k]

    private fun nextNonEmpty(from: Int): Int {
        var k = from
        while (k < segments && segStart[k] == segEnd[k]) k++
        return k
    }

    // Segments after k that continue k's bytes in the same link (a gap settled to its full width).
    private fun runEndFrom(k: Int): Int {
        var end = segEnd[k]
        var j = k + 1
        while (j < segments && segLink[j] == segLink[k] && segStart[j] == end) {
            end = segEnd[j]
            j++
        }
        return j
    }

    private fun advance() {
        when (phase) {
            Phase.Patching -> {
                flushStage() // the stage is full: its bytes go to their place, and it takes the next ones
                return
            }
            Phase.Prefix -> throw ChainStateException.PrefixOverrun(end - prefixStart)
            Phase.Writing -> Unit
        }
        val written = position()
        if (segments > 0) closeTail()
        if (segments > 0 && written >= maxBytesInt) {
            // Too large already: count the rest in one reused link instead of holding it.
            if (discardLink < 0) {
                addLink(pool.acquireLink(MIN_LINK_BYTES), isBorrowed = false)
                discardLink = links.size - 1
            }
            useChunk(links[discardLink] as PlatformBuffer, discardLink, 0)
            openSegment(discardLink, 0)
            return
        }
        val chunk =
            (if (links.isEmpty() && firstLinkBytes > 0) (pool as? IoBufferPool)?.takeSmall(firstLinkBytes) else null)
                ?: pool.acquireLink(MIN_LINK_BYTES)
        addLink(chunk, isBorrowed = false)
        useChunk(chunk, links.size - 1, 0)
        openSegment(links.size - 1, 0)
    }

    // The size the next value is expected to have, for its first link; cleared when the value ends.
    private var firstLinkBytes = 0

    /**
     * Says the next value is expected to be [bytes] long (a codec's exact or maximum size). On `BufferPool.io` the first
     * link is then the smallest small-class run that holds it (256 B to 16 KiB), so a held value of that size pins
     * about its own size and not a 64 KiB run, with no copy. A value that turns out longer simply continues in full runs.
     * The hint is for one value: sealing or releasing the chain clears it.
     */
    @InternalBufferApi
    fun expectBytes(bytes: Int) {
        firstLinkBytes = bytes
    }

    // Makes [chunk] (link [index]) the tail and points the cursor at [at] in it.
    private fun useChunk(
        chunk: PlatformBuffer,
        index: Int,
        at: Int,
    ) {
        current = chunk
        tail = chunk
        currentLink = index
        swap = chunk.byteOrder != byteOrder
        chunk.setLimit(chunk.capacity) // a delegated write may reach any byte of the link
        resolveSink(chunk)
        pos = at
        end = chunk.capacity
    }

    private fun resolveSink(chunk: PlatformBuffer) {
        val managed = chunk.managedMemoryAccess
        if (managed != null) {
            sink = Sink.Array
            sinkArray = managed.backingArray
            sinkArrayOffset = managed.arrayOffset
            return
        }
        sink =
            when (nativeWrites) {
                NativeLinkWrites.Indexed -> Sink.Generic
                NativeLinkWrites.Staged -> Sink.Staged
                NativeLinkWrites.Address -> {
                    sinkAddress = addressOf(chunk)
                    if (sinkAddress != 0L) Sink.Address else Sink.Generic
                }
            }
    }

    // A JVM direct buffer reports its address only when java.nio is opened to this module; without
    // that, reading it throws. Ask once per chain and keep to the generic path after a refusal.
    @Suppress("TooGenericExceptionCaught", "SwallowedException", "ReturnCount")
    private fun addressOf(chunk: PlatformBuffer): Long {
        if (!addressesReadable) return 0L
        val native = chunk.nativeMemoryAccess ?: return 0L
        return try {
            native.nativeAddress
        } catch (refused: RuntimeException) {
            addressesReadable = false
            0L
        }
    }

    private fun addLink(
        link: ReadBuffer,
        isBorrowed: Boolean,
    ) {
        if (links.size == borrowed.size) borrowed = borrowed.copyOf(links.size * 2)
        borrowed[links.size] = isBorrowed
        links.add(link)
    }

    // Removes and frees link [index]: an owned chunk goes back to the pool raw, exactly once (it
    // leaves the list here); a borrowed slice drops its reference (a no-op unless pooled).
    private fun free(index: Int) {
        val link = links.removeAt(index)
        if (borrowed[index]) {
            (link as? PlatformBuffer)?.freeNativeMemory()
        } else {
            pool.release(link as PlatformBuffer)
        }
    }

    private fun closeTail() {
        val tail = segments - 1
        segEnd[tail] = pos
        closedBytes += segEnd[tail] - segStart[tail]
    }

    private fun openSegment(
        link: Int,
        start: Int,
    ) {
        if (segments == segLink.size) {
            val size = segments * 2
            segLink = segLink.copyOf(size)
            segStart = segStart.copyOf(size)
            segEnd = segEnd.copyOf(size)
        }
        segLink[segments] = link
        segStart[segments] = start
        segEnd[segments] = start
        segments++
    }

    private fun growSlots() {
        val size = depth * 2
        slotSegment = slotSegment.copyOf(size)
        slotGapEnd = slotGapEnd.copyOf(size)
        slotMax = slotMax.copyOf(size)
        slotOffset = slotOffset.copyOf(size)
    }

    private fun clearState() {
        current = noChunk
        tail = noChunk
        currentLink = -1
        swap = false
        phase = Phase.Writing
        sink = Sink.Generic
        sinkArray = EMPTY
        pos = 0
        end = 0
        discardLink = -1
        segments = 0
        closedBytes = 0
        depth = 0
        firstLinkBytes = 0
    }

    /**
     * Encodes [text] with U+FFFD substitution, returning the bytes written: each link takes every
     * whole code point that fits, and the next link resumes at the first that did not.
     *
     * Chars up to the first above U+00FF are read in place: a String holding only those is
     * Latin-1 backed, and `String.charAt`'s Latin-1 branch is the one C2 keeps inline. From there
     * on (necessarily a UTF-16-backed String) chars are copied a window at a time into [chars] and
     * encoded from it: read one by one, they cost a call per char on the JVM whenever C2 judges
     * `String.charAt`'s UTF-16 branch cold, which its process-wide profile decides, not this text.
     */
    internal fun writeUtf8Substituting(text: CharSequence): Int {
        val start = position()
        val length = text.length
        var from = 0
        while (from < length && text[from].code <= LATIN1_MAX) {
            val next = encodeLatin1IntoCurrent(text, from)
            if (next == from) advance() else from = next // nothing fit: the link is full
        }
        while (from < length) {
            var count = minOf(chars.size, length - from)
            // A pair split by the window's end would read as a lone surrogate: leave it for the next.
            if (count < length - from && text[from + count - 1].isHighSurrogate()) count--
            if (text is String) {
                text.toCharArray(chars, 0, from, from + count)
            } else {
                for (k in 0 until count) chars[k] = text[from + k]
            }
            var i = 0
            while (i < count) {
                val next = encodeIntoCurrent(count, i)
                if (next == i) advance() else i = next
            }
            from += count
        }
        return position() - start
    }

    // Encodes chars of [text] from [from] while they are Latin-1 and fit; returns the next char.
    private fun encodeLatin1IntoCurrent(
        text: CharSequence,
        from: Int,
    ): Int {
        val chunk = current
        val packed =
            when (sink) {
                Sink.Array -> {
                    val array = sinkArray
                    val base = sinkArrayOffset
                    encodeLatin1(text, from, pos, end) { index, value -> array[base + index] = value.toByte() }
                }
                Sink.Address -> {
                    val base = sinkAddress
                    encodeLatin1(text, from, pos, end) { i, value -> UnsafeMemory.putByte(base + i, value.toByte()) }
                }
                Sink.Generic -> encodeLatin1(text, from, pos, end) { index, value -> chunk[index] = value.toByte() }
                Sink.Staged -> {
                    val array = textStageArray
                    val base = textStageOffset
                    val staged =
                        encodeLatin1(text, from, 0, minOf(end - pos, TEXT_STAGE_BYTES)) { index, value ->
                            array[base + index] = value.toByte()
                        }
                    copyStaged(staged.toInt())
                    staged + pos
                }
            }
        pos = packed.toInt()
        return (packed ushr Int.SIZE_BITS).toInt()
    }

    private fun encodeIntoCurrent(
        count: Int,
        from: Int,
    ): Int {
        val window = chars
        val chunk = current
        val packed =
            when (sink) {
                Sink.Array -> {
                    val array = sinkArray
                    val base = sinkArrayOffset
                    encodeUtf8(window, from, count, pos, end) { index, value -> array[base + index] = value.toByte() }
                }
                Sink.Address -> {
                    val base = sinkAddress
                    encodeUtf8(window, from, count, pos, end) { i, value ->
                        UnsafeMemory.putByte(base + i, value.toByte())
                    }
                }
                Sink.Generic ->
                    encodeUtf8(window, from, count, pos, end) { index, value -> chunk[index] = value.toByte() }
                Sink.Staged -> {
                    val array = textStageArray
                    val base = textStageOffset
                    val staged =
                        encodeUtf8(window, from, count, 0, minOf(end - pos, TEXT_STAGE_BYTES)) { index, value ->
                            array[base + index] = value.toByte()
                        }
                    copyStaged(staged.toInt())
                    staged + pos
                }
            }
        pos = packed.toInt()
        return (packed ushr Int.SIZE_BITS).toInt()
    }

    // Copies the first [count] staged text bytes to the cursor in one bulk write.
    private fun copyStaged(count: Int) {
        if (count == 0) return
        textStage.position(0)
        textStage.setLimit(count)
        current.position(pos)
        current.write(textStage)
    }

    private companion object {
        const val TEXT_STAGE_BYTES = 2048
        const val INITIAL_SEGMENTS = 4
        const val INITIAL_SLOTS = 2
        const val MIN_LINK_BYTES = 8
        const val DEFAULT_GAP_CLOSE_LIMIT = 1024
        const val TEXT_WINDOW_CHARS = 512
        const val LATIN1_MAX = 0xFF
        const val NO_FILL = "a chain has no remaining space to fill"
        val EMPTY = ByteArray(0)
    }
}

/**
 * Encodes chars of [text] from [from] as UTF-8 into byte indices `[start, end)` through [put] while
 * they are below U+0100, stopping at the first that is not or does not fit. Returns `(next char
 * index shl 32) or next byte`.
 */
@Suppress("MagicNumber", "LoopWithTooManyJumpStatements") // stops at a char that does not fit or is not Latin-1
private inline fun encodeLatin1(
    text: CharSequence,
    from: Int,
    start: Int,
    end: Int,
    put: (Int, Int) -> Unit,
): Long {
    val length = text.length
    var i = from
    var p = start
    while (i < length) {
        val c = text[i].code
        if (c < 0x80) {
            if (p >= end) break
            put(p++, c)
        } else if (c < 0x100) {
            if (p + 2 > end) break
            put(p, 0xC0 or (c shr 6))
            put(p + 1, 0x80 or (c and 0x3F))
            p += 2
        } else {
            break
        }
        i++
    }
    return (i.toLong() shl Int.SIZE_BITS) or p.toLong()
}

/**
 * Encodes chars `[from, length)` of [text] as UTF-8 into byte indices `[start, end)` through [put],
 * stopping at the first code point that does not fit whole. Returns `(next char index shl 32) or
 * next byte`. Unpaired surrogates become U+FFFD, matching the library's substituting encoder.
 */
@Suppress("MagicNumber", "CyclomaticComplexMethod", "LoopWithTooManyJumpStatements", "LongParameterList")
private inline fun encodeUtf8(
    text: CharArray,
    from: Int,
    length: Int,
    start: Int,
    end: Int,
    put: (Int, Int) -> Unit,
): Long {
    var i = from
    var p = start
    while (i < length) {
        val c = text[i].code
        if (c < 0x80) {
            if (p >= end) break
            put(p++, c)
            i++
        } else if (c < 0x800) {
            if (p + 2 > end) break
            put(p, 0xC0 or (c shr 6))
            put(p + 1, 0x80 or (c and 0x3F))
            p += 2
            i++
        } else if (c and 0xF800 != 0xD800) {
            if (p + 3 > end) break
            put(p, 0xE0 or (c shr 12))
            put(p + 1, 0x80 or ((c shr 6) and 0x3F))
            put(p + 2, 0x80 or (c and 0x3F))
            p += 3
            i++
        } else if (c < 0xDC00 && i + 1 < length && text[i + 1].code and 0xFC00 == 0xDC00) {
            if (p + 4 > end) break
            val cp = 0x10000 + ((c - 0xD800) shl 10) + (text[i + 1].code - 0xDC00)
            put(p, 0xF0 or (cp shr 18))
            put(p + 1, 0x80 or ((cp shr 12) and 0x3F))
            put(p + 2, 0x80 or ((cp shr 6) and 0x3F))
            put(p + 3, 0x80 or (cp and 0x3F))
            p += 4
            i += 2
        } else {
            if (p + 3 > end) break
            put(p, 0xEF)
            put(p + 1, 0xBF)
            put(p + 2, 0xBD)
            p += 3
            i++
        }
    }
    return (i.toLong() shl Int.SIZE_BITS) or p.toLong()
}

/** The outcome of [ChainedWriteBuffer.seal]. */
sealed interface ChainSeal {
    /** The value, as [segments] the caller owns: close it, or give it away. */
    class Fits(
        val segments: ByteSegments,
    ) : ChainSeal

    /** [needed] bytes were written against a bound of [max]; nothing past the bound was kept. */
    class TooLarge(
        val needed: Int,
        val max: Int,
    ) : ChainSeal
}

/** An open prefix gap of a [ChainedWriteBuffer], by nesting depth. */
@JvmInline
value class PrefixSlot internal constructor(
    @PublishedApi internal val depth: Int,
)

/** Misuse of a [ChainedWriteBuffer]; the chain is unchanged when one is thrown. */
sealed class ChainStateException(
    message: String,
) : IllegalStateException(message) {
    /** [slot] is not the innermost open prefix ([innermost], -1 when none is open). */
    class PrefixOutOfOrder(
        val slot: Int,
        val innermost: Int,
    ) : ChainStateException("prefix slot $slot is not the innermost open slot ($innermost)")

    /** The chain was sealed while [open] prefixes were still unsettled. */
    class PrefixOpen(
        val open: Int,
    ) : ChainStateException("$open prefix slot(s) still open")

    /** [requested] bytes do not fit the [available] bytes of the gap or link. */
    class PrefixTooLarge(
        val requested: Int,
        val available: Int,
    ) : ChainStateException("prefix of $requested byte(s) does not fit $available")

    /** The prefix writer wrote past the [declared] bytes of its prefix. */
    class PrefixOverrun(
        val declared: Int,
    ) : ChainStateException("prefix writer wrote past its $declared declared byte(s)")

    /** The prefix writer wrote [written] bytes where [declared] were declared. */
    class PrefixLengthMismatch(
        val declared: Int,
        val written: Int,
    ) : ChainStateException("prefix declared $declared byte(s), wrote $written")

    /** A prefix was reserved or settled at [position] while seeked back from the [end]. */
    class NotAtEnd(
        val position: Int,
        val end: Int,
    ) : ChainStateException("at $position, not at the end $end")
}

/** The chain's end of [TextSinks]: lenient UTF-8 written straight into the chain's own links. */
@OptIn(InternalBufferApi::class)
internal object ChainText : ChainTextSink {
    override fun writeSubstituting(
        writer: WriteBuffer,
        text: CharSequence,
    ): Int = if (writer is ChainedWriteBuffer) writer.writeUtf8Substituting(text) else -1

    override fun refusesFill(writer: WriteBuffer): Boolean = writer is ChainedWriteBuffer
}
