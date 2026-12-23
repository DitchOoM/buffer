@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A scoped read lends its bytes to the block: refused after it, wherever the stream had them. Inside the block the stream is past those
 * bytes: what else is read or peeked there is what follows them, and leaves the block's own reading alone.
 */
class StreamScopedReadTests {
    /** A stream that holds the bytes 0, 1, 2 and so on, and how many of them the block reads. */
    private class Case(
        val name: String,
        val size: Int,
        val fill: (StreamProcessor, BufferPool) -> Unit,
    )

    private fun counting(
        buffer: ReadWriteBuffer,
        from: Int,
        count: Int,
    ): ReadWriteBuffer {
        repeat(count) { buffer.writeByte((from + it).toByte()) }
        buffer.resetForRead()
        return buffer
    }

    private fun chunks(
        vararg sizes: Int,
        memory: (BufferPool) -> ReadWriteBuffer = { it.acquire(CHUNK.bytes) },
    ): (StreamProcessor, BufferPool) -> Unit =
        { stream, pool ->
            var from = 0
            for (size in sizes) {
                stream.append(counting(memory(pool), from, size))
                from += size
            }
        }

    private fun segments(vararg sizes: Int): (StreamProcessor, BufferPool) -> Unit =
        { stream, pool ->
            var from = 0
            for (size in sizes) {
                stream.append(byteSegmentsOfChunk(counting(pool.acquire(CHUNK.bytes), from, size)))
                from += size
            }
        }

    private fun chain(size: Int): (StreamProcessor, BufferPool) -> Unit =
        { stream, pool ->
            val chain = ChainedWriteBuffer(pool)
            repeat(size) { chain.writeByte(it.toByte()) }
            stream.append((chain.seal() as ChainSeal.Fits).segments)
        }

    /** A chunk in front of a held run: the stream reads both through the one path. */
    private val chunkThenRun: (StreamProcessor, BufferPool) -> Unit =
        { stream, pool ->
            stream.append(counting(pool.acquire(CHUNK.bytes), 0, 24))
            stream.append(byteSegmentsOfChunk(counting(pool.acquire(CHUNK.bytes), 24, 24)))
        }

    private val cases =
        listOf(
            Case("a whole chunk", 16, chunks(16, 32)),
            Case("part of a chunk", 16, chunks(48)),
            Case("a whole chunk of the app's", 16, chunks(16, 32) { BufferFactory.Default.allocate(CHUNK.bytes) }),
            Case("part of a chunk of the app's", 16, chunks(48) { BufferFactory.Default.allocate(CHUNK.bytes) }),
            Case("two chunks", 16, chunks(9, 39)),
            Case("a whole run", 16, segments(16, 32)),
            Case("part of a run", 16, segments(48)),
            Case("part of a chain's run", 16, chain(48)),
            Case("two runs", 16, segments(9, 39)),
            Case("a whole chunk before a run", 24, chunkThenRun),
            Case("part of a chunk before a run", 16, chunkThenRun),
            Case("a chunk and a run", 32, chunkThenRun),
        )

    private fun refused(read: () -> Unit): Boolean =
        try {
            read()
            false
        } catch (_: IllegalStateException) {
            true
        }

    @Test
    fun whatTheBlockKeptIsRefused() {
        val problems = ArrayList<String>()
        for (case in cases) {
            val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = CHUNK.bytes)
            val stream = StreamProcessor.create(pool)
            case.fill(stream, pool)
            val kept = ArrayList<Pair<String, ReadBuffer>>()
            stream.readBufferScoped(case.size) {
                kept += "the buffer" to this
                kept += "its slice" to slice()
                kept += "a range of it" to slice(position() + 1, 4)
                kept += "a slice of its slice" to slice().slice()
                for ((what, bytes) in kept) assertEquals(if (what == "a range of it") 1 else 0, bytes[bytes.position()].toInt(), case.name)
            }
            for ((what, bytes) in kept) {
                if (!refused { bytes[0] }) problems += "${case.name}: $what[0]"
                if (!refused { bytes.slice() }) problems += "${case.name}: $what.slice()"
                if (!refused { bytes.readByte() }) problems += "${case.name}: $what.readByte()"
            }
            stream.release()
        }
        assertEquals(emptyList(), problems)
    }

    @Test
    fun theStreamIsPastTheBytesInsideTheBlock() {
        val problems = ArrayList<String>()
        for (case in cases) {
            val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = CHUNK.bytes)
            val stream = StreamProcessor.create(pool)
            case.fill(stream, pool)

            fun expect(
                what: String,
                expected: Any,
                actual: Any,
            ) {
                if (expected != actual) problems += "${case.name}: $what is $actual, not $expected"
            }
            stream.readBufferScoped(case.size) {
                expect("the first byte", 0, readByte().toInt())
                expect("available", TOTAL - case.size, stream.available())
                expect("a peek", case.size, stream.peekByte().toInt())
                expect("the byte after a peek", 1, readByte().toInt())
                expect("a peek further on", case.size + 5, stream.peekByte(5).toInt())
                expect("a read", case.size, stream.readByte().toInt())
                expect("a scoped read", case.size + 1, stream.readBufferScoped(2) { readByte().toInt() })
                val segments = stream.readSegments(2)
                segments.forEachRun { expect("segments", case.size + 3, it[it.position()].toInt()) }
                segments.close()
                val owned = stream.readBuffer(2)
                expect("a buffer", case.size + 5, owned.readByte().toInt())
                owned.freeIfNeeded()
                expect("what is left for the block", case.size - 2, remaining())
                expect("the rest", (2 until case.size).toList(), List(remaining()) { readByte().toInt() })
            }
            expect("available after the block", TOTAL - case.size - 7, stream.available())
            expect("the next byte", case.size + 7, stream.readByte().toInt())
            stream.release()
        }
        assertEquals(emptyList(), problems)
    }

    /** The bytes are the block's until it ends: the stream may be read to its end or released meanwhile, and the pool gets every buffer once. */
    @Test
    fun theBlockReadsItsBytesWhateverHappensToTheStream() {
        val meanwhile =
            listOf<Pair<String, (StreamProcessor) -> Unit>>(
                "skipped to its end" to { it.skip(it.available()) },
                "read to its end byte by byte" to { stream -> repeat(stream.available()) { stream.readByte() } },
                "read to its end in blocks" to
                    { stream -> while (stream.available() > 0) stream.readBufferScoped(minOf(5, stream.available())) { } },
                "released" to { it.release() },
                "released in a block" to { stream -> stream.readBufferScoped(stream.available()) { stream.release() } },
            )
        val problems = ArrayList<String>()
        for (case in cases) {
            for ((what, use) in meanwhile) {
                val pool = BufferPool(maxPoolSize = 16, defaultBufferSize = CHUNK.bytes)
                val stream = StreamProcessor.create(pool)
                case.fill(stream, pool)
                val read =
                    stream.readBufferScoped(case.size) {
                        use(stream)
                        val others = List(4) { pool.acquire(CHUNK.bytes).also { it.fill(0x5E) } }
                        val bytes = List(remaining()) { readByte().toInt() }
                        for (other in others) other.freeIfNeeded()
                        bytes
                    }
                if (read != List(case.size) { it }) problems += "${case.name}, $what: read $read"
                stream.release()
                val all = List(16) { pool.acquire(CHUNK.bytes) }
                all.forEachIndexed { i, buffer -> buffer[0] = i.toByte() }
                if (all.indices.any { all[it][0].toInt() != it }) problems += "${case.name}, $what: a buffer was given back twice"
                for (buffer in all) buffer.freeIfNeeded()
            }
        }
        assertEquals(emptyList(), problems)
    }

    /** A block that throws has read its bytes: the stream goes on behind them, wherever they were stored and however few it looked at. */
    @Test
    fun aBlockThatThrowsHasReadItsBytes() {
        class Stopped : RuntimeException()
        val problems = ArrayList<String>()
        for (case in cases) {
            val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = CHUNK.bytes)
            val stream = StreamProcessor.create(pool)
            case.fill(stream, pool)
            val stopped = Stopped()
            val thrown =
                assertFailsWith<Stopped>(case.name) {
                    stream.readBufferScoped(case.size) {
                        readByte()
                        throw stopped
                    }
                }
            if (thrown !== stopped) problems += "${case.name}: another throwable"
            if (stream.available() != TOTAL - case.size) problems += "${case.name}: ${stream.available()} bytes available"
            if (stream.readByte().toInt() != case.size) problems += "${case.name}: the next byte"
            stream.release()
        }
        assertEquals(emptyList(), problems)
    }

    private companion object {
        const val CHUNK = 64
        const val TOTAL = 48
    }
}
