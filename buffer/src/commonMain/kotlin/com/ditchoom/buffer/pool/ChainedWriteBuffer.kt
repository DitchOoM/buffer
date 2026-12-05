package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.TextPolicy
import com.ditchoom.buffer.UnsafeMemory
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.dispatchWriteText
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.managedMemoryAccess
import com.ditchoom.buffer.nativeMemoryAccess
import com.ditchoom.buffer.reverseBytes
import kotlin.jvm.JvmInline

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
 * - [seal] ends the value: [ChainSeal.Fits], after which [forEachLink] lends each contiguous run
 *   for a gather write and [copyTo] coalesces for a transport without one; or
 *   [ChainSeal.TooLarge] when more than [maxBytes] were written (the excess is counted, not kept).
 * - [release] returns every link to [pool] exactly once and makes the chain writable again.
 *
 * One owner, one writer. Links lent by [forEachLink] are valid only during the call.
 */
@Suppress("TooManyFunctions", "LargeClass") // the member count is WriteBuffer's, not a design choice
class ChainedWriteBuffer(
    private val pool: BufferPool,
    override val byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
    val maxBytes: Int = Int.MAX_VALUE,
) : WriteBuffer {
    // Links in order: pooled chunks this chain owns, or slices of borrowed buffers ([linkBorrowed]).
    private val links = ArrayList<ReadBuffer>()

    // Which links are borrowed slices; every other link is a raw chunk this chain owns and returns.
    private var borrowed = BooleanArray(INITIAL_SEGMENTS)
    private val noChunk = BufferFactory.managed().allocate(0)
    private var current: PlatformBuffer = noChunk
    private var currentLink = -1

    // The tail link; `current` is it except while a seek-back patch writes through `stage`.
    private var tail: PlatformBuffer = noChunk
    private val stage = BufferFactory.managed().allocate(Long.SIZE_BYTES)

    // Where settle's writer puts a prefix before it is copied into its gap: a small heap buffer in
    // the chain's byte order, so the link's own position and limit are never touched to bound it.
    private var prefixStage = BufferFactory.managed().allocate(Long.SIZE_BYTES, byteOrder)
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

    // Text is encoded from here, a window at a time (see writeUtf8Substituting).
    private val chars = CharArray(TEXT_WINDOW_CHARS)

    // Past maxBytes, bytes are counted into this one reused link and never handed out.
    private var discardLink = -1

    // Segment k is [segStart[k], segEnd[k]) of links[segLink[k]]; the last is the tail, whose end
    // is current.position() while it is written. Gaps lie between segments.
    private var segLink = IntArray(INITIAL_SEGMENTS)
    private var segStart = IntArray(INITIAL_SEGMENTS)
    private var segEnd = IntArray(INITIAL_SEGMENTS)

    @PublishedApi
    internal var segments: Int = 0
        private set

    // Bytes in every segment before the tail.
    private var closedBytes = 0

    // Open prefix slots, innermost last: the segment that starts at the gap's end, the gap's end,
    // its width, and the chain position the body started at.
    private var slotSegment = IntArray(INITIAL_SLOTS)
    private var slotGapEnd = IntArray(INITIAL_SLOTS)
    private var slotMax = IntArray(INITIAL_SLOTS)
    private var slotOffset = IntArray(INITIAL_SLOTS)
    private var depth = 0

    private var runEnd = 0

    /** Largest move [settle] makes to close a gap inside a link; above it the link is split. */
    internal var gapCloseLimit = DEFAULT_GAP_CLOSE_LIMIT

    override fun position(): Int = if (phase == Phase.Patching) patchAt + stage.position() else end()

    private fun end(): Int = if (segments == 0) 0 else closedBytes + tail.position() - segStart[segments - 1]

    /**
     * Seeks back to overwrite bytes already written (a fixed-width back-patch); writes then
     * overwrite and may not pass the end. Seeking to the end resumes appending. Past the end is a
     * [com.ditchoom.buffer.BufferOverflowException]; a negative position an [IllegalArgumentException].
     */
    @Suppress("ThrowsCount") // sealed, negative, past the end: three distinct refusals
    override fun position(newPosition: Int) {
        if (phase == Phase.Sealed) throw ChainStateException.SealedChain()
        val end = if (phase == Phase.Patching) patchEnd else end()
        if (phase == Phase.Patching) flushStage()
        when {
            newPosition == end -> if (phase == Phase.Patching) endPatch()
            newPosition < 0 -> throw IllegalArgumentException("negative position $newPosition")
            newPosition > end -> throw BufferOverflowException("position $newPosition is past the end $end")
            else -> {
                if (phase == Phase.Writing) {
                    patchEnd = end
                    phase = Phase.Patching
                    current = stage
                    swap = stage.byteOrder != byteOrder
                    resolveSink(stage)
                }
                patchAt = newPosition
            }
        }
    }

    private fun flushStage() {
        val staged = stage.position()
        for (i in 0 until staged) setWritten(patchAt + i, stage[i])
        patchAt += staged
        stage.resetForWrite()
    }

    private fun endPatch() {
        phase = Phase.Writing
        useChunk(tail, currentLink)
    }

    /** [maxBytes]: writes past it are counted and reported by [seal], not thrown. */
    override fun limit(): Int = maxBytes

    override fun setLimit(limit: Int) {
        if (limit != maxBytes) throw UnsupportedOperationException("the chain's bound is fixed at construction")
    }

    /** Ends the value. Writes are refused until [release] or [resetForWrite]. */
    fun seal(): ChainSeal {
        if (depth != 0) throw ChainStateException.PrefixOpen(depth)
        if (phase == Phase.Patching) position(patchEnd)
        if (phase == Phase.Writing) {
            phase = Phase.Sealed
            if (segments > 0) {
                segEnd[segments - 1] = current.position()
                current.setLimit(current.position()) // every further write reaches advance(), which refuses it
            }
        }
        val written = position()
        return if (written > maxBytes) ChainSeal.TooLarge(written, maxBytes) else ChainSeal.Fits(written, linkCount())
    }

    /** Empties the chain, keeping its first link for the next value and returning the rest. */
    override fun resetForWrite() {
        if (links.isEmpty() || borrowed[0] || discardLink == 0) {
            release()
            return
        }
        while (links.size > 1) free(links.size - 1)
        val first = links[0] as PlatformBuffer
        clearState()
        first.resetForWrite()
        useChunk(first, 0)
        openSegment(0, 0)
    }

    /** Returns every link to the pool once. The chain is writable again; the next write acquires. */
    fun release() {
        while (links.isNotEmpty()) free(links.size - 1)
        clearState()
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        if (!current.hasRemaining()) advance()
        current.writeByte(byte)
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        if (current.remaining() < Short.SIZE_BYTES) advance()
        current.writeShort(if (swap) short.reverseBytes() else short)
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        if (current.remaining() < Int.SIZE_BYTES) advance()
        current.writeInt(if (swap) int.reverseBytes() else int)
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        if (current.remaining() < Long.SIZE_BYTES) advance()
        current.writeLong(if (swap) long.reverseBytes() else long)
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
            if (!current.hasRemaining()) advance()
            val n = minOf(left, current.remaining())
            current.writeBytes(bytes, from, n)
            from += n
            left -= n
        }
        return this
    }

    /** Copies [buffer]'s remaining bytes link by link; its limit is restored afterwards. */
    override fun write(buffer: ReadBuffer) {
        val end = buffer.limit()
        try {
            while (buffer.position() < end) {
                if (!current.hasRemaining()) advance()
                buffer.setLimit(minOf(end, buffer.position() + current.remaining()))
                current.write(buffer)
            }
        } finally {
            buffer.setLimit(end)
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
        if (phase != Phase.Writing) throw ChainStateException.SealedChain()
        if (segments == 0) advance()
        if (position() + length > maxBytes || discardLink >= 0) {
            closedBytes += length // counted, not kept: the value is already too large
            buffer.position(buffer.limit())
            return
        }
        val view = buffer.slice()
        buffer.position(buffer.limit())
        val resumeAt = current.position()
        closeTail()
        addLink(view, isBorrowed = true)
        openSegment(links.size - 1, 0)
        segEnd[segments - 1] = length
        closedBytes += length
        openSegment(currentLink, resumeAt)
    }

    override fun writeString(
        text: CharSequence,
        charset: Charset,
    ): WriteBuffer {
        if (charset != Charset.UTF8) throw UnsupportedOperationException("ChainedWriteBuffer encodes UTF-8 only")
        writeUtf8Substituting(text)
        return this
    }

    override fun <W> writeText(
        text: CharSequence,
        policy: TextPolicy<W, *>,
    ): W = dispatchWriteText(text, policy) { t -> writeUtf8Substituting(t) }

    @Suppress("ThrowsCount") // sealed, out of range, borrowed: three distinct refusals
    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        if (phase == Phase.Sealed) throw ChainStateException.SealedChain()
        if (phase == Phase.Patching) flushStage()
        setWritten(index, byte)
        return this
    }

    private fun setWritten(
        index: Int,
        byte: Byte,
    ) {
        if (index !in 0 until end()) throw IndexOutOfBoundsException("index $index outside 0 until ${end()}")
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

    override fun setIndexNumberAndByteSize(
        index: Int,
        number: Long,
        byteSize: Int,
    ): WriteBuffer {
        check(byteSize in 1..Long.SIZE_BYTES) { "byte size out of range" }
        for (i in 0 until byteSize) {
            val shift = if (byteOrder == ByteOrder.BIG_ENDIAN) byteSize - 1 - i else i
            set(index + i, (number shr (shift * Byte.SIZE_BITS)).toByte())
        }
        return this
    }

    override fun fill(value: Byte): WriteBuffer = throw UnsupportedOperationException(NO_FILL)

    override fun fill(value: Short): WriteBuffer = throw UnsupportedOperationException(NO_FILL)

    override fun fill(value: Int): WriteBuffer = throw UnsupportedOperationException(NO_FILL)

    override fun fill(value: Long): WriteBuffer = throw UnsupportedOperationException(NO_FILL)

    // ===== Prefixes =====

    /**
     * Leaves a gap of [maxWidth] bytes for a prefix [settle] writes later; the bytes written after
     * this call are the body [bytesAfter] measures. The gap never spans two links.
     */
    @Suppress("ThrowsCount") // seeked back, too wide, no link wide enough
    fun reserve(maxWidth: Int): PrefixSlot {
        if (phase == Phase.Patching) throw ChainStateException.NotAtEnd(patchAt + stage.position(), patchEnd)
        if (maxWidth < 1) throw ChainStateException.PrefixTooLarge(maxWidth, 1)
        if (current.remaining() < maxWidth) advance()
        if (current.remaining() < maxWidth) throw ChainStateException.PrefixTooLarge(maxWidth, current.remaining())
        val gapStart = current.position()
        val gapEnd = gapStart + maxWidth
        val tail = segments - 1
        val bodyOffset = closedBytes + gapStart - segStart[tail]
        // Nothing written to the tail since its start: the gap becomes headroom, or, when the
        // innermost open gap ends right here, stacks on it in the same segment.
        val tailEmpty = segStart[tail] == gapStart
        if (tailEmpty && (depth == 0 || slotSegment[depth - 1] != tail || slotGapEnd[depth - 1] == gapStart)) {
            segStart[tail] = gapEnd
        } else {
            closeTail()
            openSegment(segLink[tail], gapEnd)
        }
        current.position(gapEnd)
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
     * must be the innermost open slot. The buffer [write] receives is bounded to the prefix and
     * valid only during the call.
     */
    inline fun settle(
        slot: PrefixSlot,
        width: Int,
        write: (WriteBuffer) -> Unit,
    ) {
        write(openPrefix(slot, width))
        commitPrefix(slot, width)
    }

    @Suppress("ThrowsCount") // seeked back, out of order, too wide
    @PublishedApi
    internal fun openPrefix(
        slot: PrefixSlot,
        width: Int,
    ): WriteBuffer {
        val d = slot.depth
        if (phase == Phase.Patching) throw ChainStateException.NotAtEnd(patchAt + stage.position(), patchEnd)
        if (d != depth - 1) throw ChainStateException.PrefixOutOfOrder(d, depth - 1)
        if (width < 0 || width > slotMax[d]) throw ChainStateException.PrefixTooLarge(width, slotMax[d])
        if (width > prefixStage.capacity) prefixStage = BufferFactory.managed().allocate(width, byteOrder)
        prefixStage.resetForWrite()
        prefixStage.setLimit(width)
        return prefixStage
    }

    @PublishedApi
    internal fun commitPrefix(
        slot: PrefixSlot,
        width: Int,
    ) {
        val written = prefixStage.position()
        if (written != width) throw ChainStateException.PrefixLengthMismatch(width, written)
        val d = slot.depth
        val s = slotSegment[d]
        val gapEnd = slotGapEnd[d]
        putPrefix(segLink[s], gapEnd - width, width)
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

    // Copies the staged prefix into link [link] at [at]: through the resolved sink when it is the
    // current link, else through the link itself.
    private fun putPrefix(
        link: Int,
        at: Int,
        width: Int,
    ) {
        val staged = prefixStage
        if (link == currentLink) {
            when (sink) {
                Sink.Array -> for (i in 0 until width) sinkArray[sinkArrayOffset + at + i] = staged[i]
                Sink.Address -> for (i in 0 until width) UnsafeMemory.putByte(sinkAddress + at + i, staged[i])
                Sink.Generic -> for (i in 0 until width) tail[at + i] = staged[i]
            }
        } else {
            val chunk = links[link] as PlatformBuffer
            for (i in 0 until width) chunk[at + i] = staged[i]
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
        if (last == segments - 1) current.position(current.position() - delta)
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

    // ===== Hand-out =====

    private fun linkCount(): Int {
        if (segments == 0) return 0
        var count = 0
        var k = nextNonEmpty(0)
        while (k < segments) {
            count++
            k = nextNonEmpty(runEndFrom(k))
        }
        return count
    }

    /**
     * Lends each contiguous run of a sealed chain to [action], in order, for a gather write. The
     * view is valid only during the call.
     */
    inline fun forEachLink(action: (ReadBuffer) -> Unit) {
        var k = beginHandOut()
        try {
            while (k < segments) {
                action(runView(k))
                k = nextRun()
            }
        } finally {
            endHandOut()
        }
    }

    /** Copies a sealed chain's bytes into [destination]: the coalescing path for a transport with no gather write. */
    fun copyTo(destination: WriteBuffer) {
        forEachLink { destination.write(it) }
    }

    @PublishedApi
    internal fun beginHandOut(): Int {
        when (phase) {
            Phase.Writing, Phase.Patching -> throw ChainStateException.NotSealed()
            Phase.Sealed -> if (position() > maxBytes) throw ChainStateException.SealedTooLarge(position(), maxBytes)
        }
        return nextNonEmpty(0)
    }

    @PublishedApi
    internal fun runView(k: Int): ReadBuffer {
        runEnd = runEndFrom(k)
        val link = links[segLink[k]]
        link.setLimit(if (borrowed[segLink[k]]) segEnd[runEnd - 1] else (link as PlatformBuffer).capacity)
        link.position(segStart[k])
        link.setLimit(segEnd[runEnd - 1])
        return link
    }

    @PublishedApi
    internal fun nextRun(): Int = nextNonEmpty(runEnd)

    @PublishedApi
    internal fun endHandOut() {
        if (segments == 0) return
        current.setLimit(current.capacity)
        current.position(segEnd[segments - 1])
        current.setLimit(current.position())
    }

    // ===== Internals =====

    private enum class Phase { Writing, Patching, Sealed }

    private enum class Sink { Array, Address, Generic }

    private fun endOf(k: Int): Int = if (k == segments - 1) tail.position() else segEnd[k]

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
            Phase.Sealed -> throw ChainStateException.SealedChain()
            Phase.Patching -> {
                flushStage() // the stage is full: its bytes go to their place, and it takes the next ones
                return
            }
            Phase.Writing -> Unit
        }
        val written = position()
        if (segments > 0) closeTail()
        if (segments > 0 && written >= maxBytes) {
            // Too large already: count the rest in one reused link instead of holding it.
            if (discardLink < 0) {
                addLink(pool.acquireLink(MIN_LINK_BYTES), isBorrowed = false)
                discardLink = links.size - 1
            }
            val discard = links[discardLink] as PlatformBuffer
            discard.resetForWrite()
            useChunk(discard, discardLink)
            openSegment(discardLink, 0)
            return
        }
        val chunk = pool.acquireLink(MIN_LINK_BYTES)
        addLink(chunk, isBorrowed = false)
        useChunk(chunk, links.size - 1)
        openSegment(links.size - 1, 0)
    }

    private fun useChunk(
        chunk: PlatformBuffer,
        index: Int,
    ) {
        current = chunk
        tail = chunk
        currentLink = index
        swap = chunk.byteOrder != byteOrder
        resolveSink(chunk)
    }

    private fun resolveSink(chunk: PlatformBuffer) {
        val managed = chunk.managedMemoryAccess
        val address = if (managed == null) addressOf(chunk) else 0L
        when {
            managed != null -> {
                sink = Sink.Array
                sinkArray = managed.backingArray
                sinkArrayOffset = managed.arrayOffset
            }
            address != 0L -> {
                sink = Sink.Address
                sinkAddress = address
            }
            else -> sink = Sink.Generic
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
        segEnd[tail] = current.position()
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
        discardLink = -1
        segments = 0
        closedBytes = 0
        depth = 0
    }

    /**
     * Encodes [text] with U+FFFD substitution, returning the bytes written: each link takes every
     * whole code point that fits, and the next link resumes at the first that did not.
     *
     * Chars are copied a window at a time into [chars] and encoded from there. Reading them one by
     * one through `CharSequence.get` costs a call per char on the JVM whenever C2 judges
     * `String.charAt`'s UTF-16 branch cold, which its process-wide profile decides, not this text.
     */
    private fun writeUtf8Substituting(text: CharSequence): Int {
        val start = position()
        val length = text.length
        var from = 0
        while (from < length) {
            var count = minOf(chars.size, length - from)
            // A pair split by the window's end would read as a lone surrogate: leave it for the next.
            if (from + count < length && text[from + count - 1].isHighSurrogate()) count--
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

    private fun encodeIntoCurrent(
        count: Int,
        from: Int,
    ): Int {
        val window = chars
        val chunk = current
        val start = chunk.position()
        val end = chunk.limit()
        val packed =
            when (sink) {
                Sink.Array -> {
                    val array = sinkArray
                    val base = sinkArrayOffset
                    encodeUtf8(window, from, count, start, end) { index, value -> array[base + index] = value.toByte() }
                }
                Sink.Address -> {
                    val base = sinkAddress
                    encodeUtf8(window, from, count, start, end) { i, value ->
                        UnsafeMemory.putByte(base + i, value.toByte())
                    }
                }
                Sink.Generic -> encodeUtf8(window, from, count, start, end) { index, value -> chunk[index] = value.toByte() }
            }
        chunk.position(packed.toInt())
        return (packed ushr Int.SIZE_BITS).toInt()
    }

    private companion object {
        const val INITIAL_SEGMENTS = 4
        const val INITIAL_SLOTS = 2
        const val MIN_LINK_BYTES = 8
        const val DEFAULT_GAP_CLOSE_LIMIT = 1024
        const val TEXT_WINDOW_CHARS = 512
        const val NO_FILL = "a chain has no remaining space to fill"
        val EMPTY = ByteArray(0)
    }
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
    /** [byteCount] bytes in [linkCount] contiguous runs, ready to hand out. */
    class Fits(
        val byteCount: Int,
        val linkCount: Int,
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

    /** The prefix writer wrote [written] bytes where [declared] were declared. */
    class PrefixLengthMismatch(
        val declared: Int,
        val written: Int,
    ) : ChainStateException("prefix declared $declared byte(s), wrote $written")

    /** A write after [ChainedWriteBuffer.seal]; release or reset the chain first. */
    class SealedChain : ChainStateException("chain is sealed")

    /** A prefix was reserved or settled at [position] while seeked back from the [end]. */
    class NotAtEnd(
        val position: Int,
        val end: Int,
    ) : ChainStateException("at $position, not at the end $end")

    /** Links were requested before [ChainedWriteBuffer.seal]. */
    class NotSealed : ChainStateException("chain is not sealed")

    /** Links were requested from a chain that sealed [ChainSeal.TooLarge]. */
    class SealedTooLarge(
        val needed: Int,
        val max: Int,
    ) : ChainStateException("chain needed $needed byte(s) against a bound of $max")
}
