package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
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
@Suppress("TooManyFunctions") // the member count is WriteBuffer's, not a design choice
class ChainedWriteBuffer(
    private val pool: BufferPool,
    override val byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
    val maxBytes: Int = Int.MAX_VALUE,
) : WriteBuffer {
    // Links in order: pooled chunks this chain owns, or slices of borrowed buffers ([linkBorrowed]).
    private val links = ArrayList<ReadBuffer>()
    private val noChunk = PooledBuffer(BufferFactory.managed().allocate(0), pool)
    private var current: PooledBuffer = noChunk
    private var currentLink = -1

    // The tail link; `current` is it except while a seek-back patch writes through `stage`.
    private var tail: PooledBuffer = noChunk
    private val stage = PooledBuffer(BufferFactory.managed().allocate(Long.SIZE_BYTES), pool)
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

    private var savedPosition = 0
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
    override fun position(newPosition: Int) {
        if (phase == Phase.Sealed) throw ChainStateException.SealedChain()
        val end = if (phase == Phase.Patching) patchEnd else end()
        if (phase == Phase.Patching) flushStage()
        when {
            newPosition == end -> if (phase == Phase.Patching) endPatch()
            newPosition < 0 -> throw IllegalArgumentException("negative position $newPosition")
            newPosition > end -> throw com.ditchoom.buffer.BufferOverflowException("position $newPosition is past the end $end")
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
        val first = links.firstOrNull()
        if (first !is PooledBuffer || discardLink == 0) {
            release()
            return
        }
        while (links.size > 1) free(links.removeAt(links.size - 1))
        clearState()
        first.resetForWrite()
        useChunk(first, 0)
        openSegment(0, 0)
    }

    /** Returns every link to the pool once. The chain is writable again; the next write acquires. */
    fun release() {
        for (k in links.indices) free(links[k])
        links.clear()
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
        links.add(view)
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
                if (link !is PooledBuffer) throw UnsupportedOperationException("a borrowed link is read-only")
                link[segStart[k] + offset] = byte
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
    fun reserve(maxWidth: Int): PrefixSlot {
        if (phase == Phase.Patching) throw ChainStateException.NotAtEnd(patchAt + stage.position(), patchEnd)
        if (maxWidth < 1) throw ChainStateException.PrefixTooLarge(maxWidth, 1)
        if (current.remaining() < maxWidth) advance()
        if (current.remaining() < maxWidth) throw ChainStateException.PrefixTooLarge(maxWidth, current.remaining())
        val gapStart = current.position()
        val gapEnd = gapStart + maxWidth
        val tail = segments - 1
        val tailHoldsAPrefix = depth > 0 && slotSegment[depth - 1] == tail
        if (segStart[tail] == gapStart && !tailHoldsAPrefix) {
            segStart[tail] = gapEnd // nothing written to the tail yet: the gap becomes headroom
        } else {
            closeTail()
            openSegment(segLink[tail], gapEnd)
        }
        current.position(gapEnd)
        if (depth == slotSegment.size) growSlots()
        slotSegment[depth] = segments - 1
        slotGapEnd[depth] = gapEnd
        slotMax[depth] = maxWidth
        slotOffset[depth] = position()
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
        val target = openPrefix(slot, width)
        try {
            write(target)
        } catch (
            @Suppress("TooGenericExceptionCaught") failure: Throwable,
        ) {
            abandonPrefix(slot)
            throw failure
        }
        commitPrefix(slot, width)
    }

    @PublishedApi
    internal fun openPrefix(
        slot: PrefixSlot,
        width: Int,
    ): WriteBuffer {
        val d = slot.depth
        if (phase == Phase.Patching) throw ChainStateException.NotAtEnd(patchAt + stage.position(), patchEnd)
        if (d != depth - 1) throw ChainStateException.PrefixOutOfOrder(d, depth - 1)
        if (width < 0 || width > slotMax[d]) throw ChainStateException.PrefixTooLarge(width, slotMax[d])
        val chunk = links[segLink[slotSegment[d]]] as PooledBuffer
        savedPosition = current.position()
        chunk.setLimit(chunk.capacity)
        chunk.position(slotGapEnd[d] - width)
        chunk.setLimit(slotGapEnd[d])
        return chunk
    }

    @PublishedApi
    internal fun commitPrefix(
        slot: PrefixSlot,
        width: Int,
    ) {
        val d = slot.depth
        val s = slotSegment[d]
        val gapEnd = slotGapEnd[d]
        val written = links[segLink[s]].position() - (gapEnd - width)
        abandonPrefix(slot)
        if (written != width) throw ChainStateException.PrefixLengthMismatch(width, written)
        segStart[s] = gapEnd - width
        if (s != segments - 1) closedBytes += width
        depth--
        closeGap(s, gapEnd - slotMax[d], gapEnd - width)
    }

    /** Restores the link [openPrefix] bounded; the slot stays open. */
    @PublishedApi
    internal fun abandonPrefix(slot: PrefixSlot) {
        val chunk = links[segLink[slotSegment[slot.depth]]] as PooledBuffer
        chunk.setLimit(chunk.capacity)
        current.position(savedPosition)
    }

    // Moves the bytes of segment s's link that follow the unused part of a gap back over it, so the
    // segment before continues into s without a split. Headroom (no segment before in this link)
    // needs no move; a move larger than gapCloseLimit leaves the split.
    @Suppress("ReturnCount") // each early return is one reason the gap stays: headroom, other link, too far
    private fun closeGap(
        s: Int,
        gapStart: Int,
        prefixStart: Int,
    ) {
        val delta = prefixStart - gapStart
        if (delta == 0 || s == 0) return
        val link = segLink[s]
        if (segLink[s - 1] != link || segEnd[s - 1] != gapStart) return
        var last = s
        while (last + 1 < segments && segLink[last + 1] == link) last++
        val end = endOf(last)
        if (end - prefixStart > gapCloseLimit) return
        val chunk = links[link] as PooledBuffer
        moveBack(chunk, prefixStart, end, delta)
        for (k in s..last) {
            segStart[k] -= delta
            if (k != segments - 1) segEnd[k] -= delta
        }
        if (last == segments - 1) current.position(current.position() - delta)
    }

    private fun moveBack(
        chunk: PooledBuffer,
        from: Int,
        to: Int,
        delta: Int,
    ) {
        if (chunk === current && sink == Sink.Array) {
            sinkArray.copyInto(sinkArray, sinkArrayOffset + from - delta, sinkArrayOffset + from, sinkArrayOffset + to)
            return
        }
        for (i in from until to) chunk[i - delta] = chunk[i]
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
        link.setLimit(if (link is PooledBuffer) link.capacity else segEnd[runEnd - 1])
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
                links.add(pool.acquire(MIN_LINK_BYTES) as PooledBuffer)
                discardLink = links.size - 1
            }
            val discard = links[discardLink] as PooledBuffer
            discard.resetForWrite()
            useChunk(discard, discardLink)
            openSegment(discardLink, 0)
            return
        }
        val chunk = pool.acquire(MIN_LINK_BYTES) as PooledBuffer
        links.add(chunk)
        useChunk(chunk, links.size - 1)
        openSegment(links.size - 1, 0)
    }

    private fun useChunk(
        chunk: PooledBuffer,
        index: Int,
    ) {
        current = chunk
        tail = chunk
        currentLink = index
        swap = chunk.byteOrder != byteOrder
        resolveSink(chunk)
    }

    private fun resolveSink(chunk: PooledBuffer) {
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
    private fun addressOf(chunk: PooledBuffer): Long {
        if (!addressesReadable) return 0L
        val native = chunk.nativeMemoryAccess ?: return 0L
        return try {
            native.nativeAddress
        } catch (refused: RuntimeException) {
            addressesReadable = false
            0L
        }
    }

    private fun free(link: ReadBuffer) {
        // Owned chunks return to the pool; a borrowed slice drops its reference (a no-op unless pooled).
        (link as? PlatformBuffer)?.freeNativeMemory()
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
     */
    private fun writeUtf8Substituting(text: CharSequence): Int {
        val start = position()
        var i = 0
        val length = text.length
        while (i < length) {
            val next = encodeIntoCurrent(text, i)
            if (next == i) advance() else i = next
        }
        return position() - start
    }

    private fun encodeIntoCurrent(
        text: CharSequence,
        from: Int,
    ): Int {
        val chunk = current
        val start = chunk.position()
        val end = chunk.limit()
        val packed =
            when (sink) {
                Sink.Array -> {
                    val array = sinkArray
                    val base = sinkArrayOffset
                    encodeUtf8(text, from, start, end) { index, value -> array[base + index] = value.toByte() }
                }
                Sink.Address -> {
                    val base = sinkAddress
                    encodeUtf8(text, from, start, end) { i, value -> UnsafeMemory.putByte(base + i, value.toByte()) }
                }
                Sink.Generic -> encodeUtf8(text, from, start, end) { index, value -> chunk[index] = value.toByte() }
            }
        chunk.position(packed.toInt())
        return (packed ushr Int.SIZE_BITS).toInt()
    }

    private companion object {
        const val INITIAL_SEGMENTS = 4
        const val INITIAL_SLOTS = 2
        const val MIN_LINK_BYTES = 8
        const val DEFAULT_GAP_CLOSE_LIMIT = 1024
        const val NO_FILL = "a chain has no remaining space to fill"
        val EMPTY = ByteArray(0)
    }
}

/**
 * Encodes [text] from [from] as UTF-8 into byte indices `[start, end)` through [put], stopping at
 * the first code point that does not fit whole. Returns `(next char index shl 32) or next byte`.
 * Unpaired surrogates become U+FFFD, matching the library's substituting encoder byte for byte.
 */
@Suppress("MagicNumber", "CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
private inline fun encodeUtf8(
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
