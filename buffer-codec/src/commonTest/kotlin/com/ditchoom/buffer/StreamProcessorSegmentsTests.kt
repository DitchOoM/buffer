@file:OptIn(UnscopedPeekApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.SegmentsGone
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.pool.runCountOf
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.UnscopedPeekApi
import com.ditchoom.buffer.stream.append
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * [StreamProcessor.append] of [ByteSegments]: every read, peek, skip and readBuffer at every
 * split of 1 to 4 runs (one-byte runs and runs with nothing to read included), and each run given back exactly once,
 * as soon as the stream has read past it.
 */
@OptIn(InternalBufferApi::class)
class StreamProcessorSegmentsTests {
    private val total = 9

    /** At least the size a stream holds a piece as it is, so a run of it is shared, not copied. */
    private val bigRun = 40
    private val data = ByteArray(total) { (0x10 + it * 7).toByte() }

    /** Every way to cut [total] bytes into 1 to 4 runs of at least one byte: the run lengths. */
    private fun shapes(): List<List<Int>> {
        val lists = ArrayList<List<Int>>()

        fun walk(
            left: Int,
            runs: List<Int>,
        ) {
            if (left == 0) {
                lists += runs
                return
            }
            if (runs.size == 4) return
            for (len in 1..left) walk(left - len, runs + len)
        }
        walk(total, emptyList())
        return lists
    }

    /** Segments over [lens] run lengths of [data]; [released] counts each run's release by index. */
    private class Built(
        val segments: ByteSegments,
        val released: IntArray,
    )

    private fun build(
        lens: List<Int>,
        offset: Int = 0,
        emptyBetween: Boolean = false,
    ): Built {
        val buffers = ArrayList<ReadBuffer>()
        var at = offset
        for (len in lens) {
            if (emptyBetween) buffers += emptyBuffer()
            val buffer = BufferFactory.managed().allocate(len.bytes)
            for (i in 0 until len) buffer.writeByte(data[(at + i) % total])
            buffer.resetForRead()
            buffers += buffer
            at += len
        }
        val released = IntArray(buffers.size)
        val segments =
            foreignByteSegments(buffers) { buffer ->
                released[buffers.indexOfFirst { it === buffer }]++
            }
        return Built(segments, released)
    }

    private fun emptyBuffer(): ReadBuffer {
        val buffer = BufferFactory.managed().allocate(1.bytes)
        buffer.resetForRead()
        buffer.setLimit(0)
        return buffer
    }

    private fun ReadBuffer.drain(): ByteArray = ByteArray(remaining()) { readByte() }

    private fun expected(
        from: Int,
        length: Int,
    ): ByteArray = data.copyOfRange(from, from + length)

    /** The indexes of the runs that end at or before [consumed] bytes, for [lens]. */
    private fun passed(
        lens: List<Int>,
        consumed: Int,
    ): Set<Int> {
        var end = 0
        val out = HashSet<Int>()
        lens.forEachIndexed { i, len ->
            end += len
            if (end <= consumed) out += i
        }
        return out
    }

    private fun assertReleased(
        lens: List<Int>,
        consumed: Int,
        built: Built,
        message: String,
    ) {
        val want = passed(lens, consumed)
        for (i in lens.indices) assertEquals(if (i in want) 1 else 0, built.released[i], "$message: run $i after $consumed bytes of $lens")
    }

    private fun processor(): StreamProcessor = StreamProcessor.create(BufferPool(defaultBufferSize = 64.bytes))

    @Test
    fun peeksAtEveryOffsetAcrossEveryShape() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            val built = build(lens)
            val stream = processor()
            stream.append(built.segments)
            assertEquals(total, stream.available())
            for (o in 0 until total) assertEquals(data[o], stream.peekByte(o), "peekByte($o) $lens")
            for (o in 0..total - 2) {
                assertEquals(
                    ((data[o].toInt() shl 8) or (data[o + 1].toInt() and 0xFF)).toShort(),
                    stream.peekShort(o),
                    "peekShort($o) $lens",
                )
            }
            for (o in 0..total - 4) {
                val want = (0 until 4).fold(0) { acc, k -> (acc shl 8) or (data[o + k].toInt() and 0xFF) }
                assertEquals(want, stream.peekInt(o), "peekInt($o) $lens")
            }
            for (o in 0..total - 8) {
                val want = (0 until 8).fold(0L) { acc, k -> (acc shl 8) or (data[o + k].toLong() and 0xFF) }
                assertEquals(want, stream.peekLong(o), "peekLong($o) $lens")
            }
            for (o in 0 until total) {
                for (max in 1..total + 2) {
                    val view = stream.peekBuffer(o, max)!!
                    val size = minOf(max, total - o)
                    assertContentEquals(expected(o, size), view.drain(), "peekBuffer($o,$max) $lens")
                    view.freeIfNeeded()
                }
            }
            assertEquals(null, stream.peekBuffer(total, 1))
            val pattern = BufferFactory.managed().allocate(total.bytes)
            pattern.writeBytes(data)
            pattern.resetForRead()
            assertTrue(stream.peekMatches(pattern), "peekMatches $lens")
            assertEquals(total, stream.available(), "peeks consume nothing")
            assertReleased(lens, 0, built, "peeks release nothing")
            stream.release()
            assertTrue(built.released.all { it == 1 }, "release gives back every run once $lens")
        }
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun mismatchIsFoundAtTheRightIndexAcrossRuns() {
        for (lens in shapes()) {
            val built = build(lens)
            val stream = processor()
            stream.append(built.segments)
            for (bad in 0 until total) {
                val pattern = BufferFactory.managed().allocate(total.bytes)
                for (i in 0 until total) pattern.writeByte(if (i == bad) (data[i] + 1).toByte() else data[i])
                pattern.resetForRead()
                assertEquals(bad, stream.peekMismatch(pattern), "peekMismatch $bad $lens")
            }
            stream.release()
        }
    }

    @Test
    fun byteAndNumberReadsAcrossEveryShapeGiveRunsBackAsTheyPass() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            run {
                val built = build(lens)
                val stream = processor()
                stream.append(built.segments)
                for (i in 0 until total) {
                    assertEquals(data[i], stream.readByte(), "readByte($i) $lens")
                    assertReleased(lens, i + 1, built, "readByte")
                }
                assertEquals(0, stream.available())
                assertEquals(open, openSegmentCount(), "no handle left $lens")
                stream.release()
            }
            run {
                // A short, an int, then a long's worth where the stream allows: 2 + 4 + 3 bytes
                val built = build(lens)
                val stream = processor()
                stream.append(built.segments)
                assertEquals(((data[0].toInt() shl 8) or (data[1].toInt() and 0xFF)).toShort(), stream.readShort())
                assertReleased(lens, 2, built, "readShort")
                assertEquals((2 until 6).fold(0) { acc, k -> (acc shl 8) or (data[k].toInt() and 0xFF) }, stream.readInt())
                assertReleased(lens, 6, built, "readInt")
                assertEquals(3, stream.available())
                stream.skip(3)
                assertReleased(lens, 9, built, "skip")
                assertEquals(open, openSegmentCount())
            }
            run {
                val built = build(lens + 8, offset = 0) // a second value follows: one 8-byte run for readLong
                val stream = processor()
                stream.append(built.segments)
                stream.skip(total)
                val want = (0 until 8).fold(0L) { acc, k -> (acc shl 8) or (data[(total + k) % total].toLong() and 0xFF) }
                assertEquals(want, stream.readLong(), "readLong $lens")
                assertEquals(open, openSegmentCount())
                assertTrue(built.released.all { it == 1 })
            }
        }
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun readBufferAtEverySplitPointKeepsItsContractAndGivesRunsBack() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            for (first in 0..total) {
                val built = build(lens)
                val stream = processor()
                stream.append(built.segments)
                val a = stream.readBuffer(first)
                assertContentEquals(expected(0, first), a.drain(), "readBuffer($first) $lens")
                (a as? PlatformBuffer)?.freeNativeMemory()
                val rest = stream.readBuffer(total - first)
                assertContentEquals(expected(first, total - first), rest.drain(), "rest $lens @ $first")
                (rest as? PlatformBuffer)?.freeNativeMemory()
                assertEquals(0, stream.available())
                assertTrue(built.released.all { it == 1 }, "every run once after the reads: ${built.released.toList()} $lens @ $first")
                assertEquals(open, openSegmentCount(), "$lens @ $first")
                stream.release()
            }
        }
    }

    @Test
    fun readBufferScopedAtEverySplitPointGivesTheBytesAndTheRunsBack() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            for (first in 0..total) {
                val built = build(lens)
                val stream = processor()
                stream.append(built.segments)
                val got = stream.readBufferScoped(first) { drain() }
                assertContentEquals(expected(0, first), got, "scoped($first) $lens")
                assertReleased(lens, first, built, "scoped")
                val rest = stream.readBufferScoped(total - first) { drain() }
                assertContentEquals(expected(first, total - first), rest, "scoped rest $lens @ $first")
                assertTrue(built.released.all { it == 1 })
                assertEquals(open, openSegmentCount(), "$lens @ $first")
            }
        }
    }

    @Test
    fun skipThenReadAtEveryPairOfSplitPointsGivesRunsBackExactlyAsTheyPass() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            for (skip in 0..total) {
                val built = build(lens)
                val stream = processor()
                stream.append(built.segments)
                stream.skip(skip)
                assertReleased(lens, skip, built, "skip")
                assertEquals(total - skip, stream.available())
                if (skip < total) assertEquals(data[skip], stream.peekByte())
                stream.skip(total - skip)
                assertTrue(built.released.all { it == 1 })
                assertEquals(open, openSegmentCount())
            }
        }
    }

    @Test
    fun runsWithNothingToReadAreGivenBackToo() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            val built = build(lens, emptyBetween = true)
            val stream = processor()
            stream.append(built.segments)
            val whole = stream.readBuffer(total)
            assertContentEquals(data, whole.drain(), "$lens")
            (whole as? PlatformBuffer)?.freeNativeMemory() // a slice of a run holds it until freed
            assertTrue(built.released.all { it == 1 }, "${built.released.toList()} $lens")
            assertEquals(open, openSegmentCount())
        }
    }

    @Test
    fun anEmptyValueIsGivenBackAtOnce() {
        val open = openSegmentCount()
        val built = build(emptyList())
        val stream = processor()
        stream.append(built.segments)
        assertEquals(0, stream.available())
        assertEquals(open, openSegmentCount())
        assertFailsWith<SegmentsGone> { built.segments.size }
    }

    @Test
    fun theCallersHandleIsDeadAtTheAppend() {
        val built = build(listOf(4, 5))
        val stream = processor()
        stream.append(built.segments)
        assertFailsWith<SegmentsGone> { built.segments.size }
        assertFailsWith<SegmentsGone> { stream.append(built.segments) }
        stream.release()
    }

    @Test
    fun releaseWithSegmentsStillHeldGivesBackEveryRunOnce() {
        val open = openSegmentCount()
        val a = build(listOf(3, 3, 3))
        val b = build(listOf(9))
        val stream = processor()
        stream.append(a.segments)
        stream.append(b.segments)
        stream.skip(4) // part way into the second run of the first value
        assertEquals(listOf(1, 0, 0), a.released.toList())
        stream.finish() // keeps what is held readable
        assertEquals(14, stream.available())
        stream.release()
        stream.release()
        assertEquals(listOf(1, 1, 1), a.released.toList())
        assertEquals(listOf(1), b.released.toList())
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun chunksAndSegmentsKeepTheirArrivalOrder() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            val built = build(lens, offset = 0)
            val second = build(lens, offset = 0)
            val stream = processor()
            val head = BufferFactory.managed().allocate(2.bytes)
            head.writeByte(0x01)
            head.writeByte(0x02)
            head.resetForRead()
            val tail = BufferFactory.managed().allocate(2.bytes)
            tail.writeByte(0x0A)
            tail.writeByte(0x0B)
            tail.resetForRead()
            stream.append(head)
            stream.append(built.segments)
            stream.append(tail)
            stream.append(second.segments)
            val want = byteArrayOf(0x01, 0x02) + data + byteArrayOf(0x0A, 0x0B) + data
            assertEquals(want.size, stream.available())
            for (o in want.indices) assertEquals(want[o], stream.peekByte(o), "peek $o $lens")
            val got = stream.readBuffer(want.size)
            assertContentEquals(want, got.drain(), "$lens")
            assertTrue(built.released.all { it == 1 } && second.released.all { it == 1 })
            assertEquals(open, openSegmentCount())
            // segments held, then a chunk after: the order must still hold once the handles are gone
            val third = build(lens)
            stream.append(third.segments)
            stream.skip(total)
            val after = BufferFactory.managed().allocate(1.bytes)
            after.writeByte(0x7F)
            after.resetForRead()
            stream.append(after)
            assertEquals(0x7F, stream.readByte())
        }
    }

    @Test
    fun aSliceOfARunKeepsItsMemoryUntilItIsFreed() {
        val open = openSegmentCount()
        val built = build(listOf(6, 3))
        val stream = processor()
        stream.append(built.segments)
        val slice = stream.readBuffer(4) // inside the first run
        stream.skip(2) // passes the first run
        stream.skip(3)
        assertEquals(open, openSegmentCount())
        assertEquals(listOf(0, 1), built.released.toList(), "the slice still holds the first run")
        assertContentEquals(expected(0, 4), slice.drain())
        (slice as PlatformBuffer).freeNativeMemory()
        (slice as PlatformBuffer).freeNativeMemory()
        assertEquals(listOf(1, 1), built.released.toList(), "freed once, however often it is freed")
    }

    @Test
    fun aPeekedViewOutlivesTheStreamPassingItsRun() {
        val built = build(listOf(5, 4))
        val stream = processor()
        stream.append(built.segments)
        val view = stream.peekBuffer(1, 3)!!
        stream.skip(9)
        assertEquals(1, built.released[1])
        assertEquals(0, built.released[0])
        assertContentEquals(expected(1, 3), view.drain())
        (view as PlatformBuffer).freeNativeMemory()
        assertEquals(listOf(1, 1), built.released.toList())
    }

    @Test
    fun readingMoreThanIsHeldIsRefused() {
        val built = build(listOf(4, 5))
        val stream = processor()
        stream.append(built.segments)
        assertFailsWith<IllegalArgumentException> { stream.readBuffer(total + 1) }
        assertFailsWith<IllegalArgumentException> { stream.skip(total + 1) }
        assertFalse(built.released.any { it != 0 })
        stream.release()
    }

    @Test
    fun readSegmentsSharesEveryRunAtEverySplitAndGivesEachBackOnce() {
        val open = openSegmentCount()
        for (lens in shapes()) {
            for (cut in 0..total) {
                val built = build(lens)
                val stream = processor()
                stream.append(built.segments)
                val first = stream.readSegments(cut)
                val second = stream.readSegments(total - cut)
                assertEquals(0, stream.available())
                assertEquals(cut.toLong(), first.size.inWholeBytes)
                val got = ArrayList<Byte>()
                for (part in listOf(first, second)) part.forEachRun { r -> while (r.remaining() > 0) got += r.readByte() }
                assertContentEquals(data.toList(), got, "readSegments($cut) of $lens")
                first.close()
                assertTrue(built.released.all { it <= 1 }, "no run given back twice: $lens at $cut")
                second.close()
                stream.release()
                assertTrue(built.released.all { it == 1 }, "every run given back once both are closed: $lens at $cut")
            }
        }
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun readSegmentsCopiesOnlyThePlainChunkBytes() {
        val open = openSegmentCount()
        val built = build(listOf(bigRun, bigRun + 1))
        val stream = processor()
        val plain =
            BufferFactory.Default.allocate(3.bytes).apply {
                writeByte(1)
                writeByte(2)
                writeByte(3)
                resetForRead()
            }
        stream.append(plain)
        stream.append(built.segments)
        val all = stream.readSegments(3 + 2 * bigRun + 1)
        assertEquals(3, all.runCountOf(), "one copied run for the chunk, then the two shared runs")
        var i = 0
        all.forEachRun { r ->
            if (i == 0) assertEquals(3, r.remaining()) else assertEquals(if (i == 1) bigRun else bigRun + 1, r.remaining())
            i++
        }
        all.close()
        stream.release()
        assertTrue(built.released.all { it == 1 })
        assertEquals(open, openSegmentCount())
    }
}
