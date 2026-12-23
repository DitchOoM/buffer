package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.withPool
import com.ditchoom.buffer.stream.BufferChunk
import com.ditchoom.buffer.stream.BufferStream
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import com.ditchoom.buffer.stream.collectToBuffer
import com.ditchoom.buffer.testkit.leakChecked
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame

/** A [StreamProcessor] of an app's class has `peekBufferScoped` from the interface: it lends as the library's own does. */
class LentPeekDefaultTests {
    private class OfAnApp(
        private val inner: StreamProcessor,
    ) : StreamProcessor by inner {
        override fun <T> peekBufferScoped(
            offset: Int,
            maxBytes: Int,
            block: ReadBuffer.() -> T,
        ): T = super.peekBufferScoped(offset, maxBytes, block)
    }

    private fun withStream(test: (StreamProcessor, BufferPool) -> Unit) {
        leakChecked { scope ->
            withPool(factory = scope.factory) { pool ->
                val stream = OfAnApp(StreamProcessor.create(pool))
                // Two pieces, so that a peek over both is a copy of its own, and one within a piece is a slice.
                for (start in listOf(0, 8)) {
                    val chunk = pool.allocate(8.bytes)
                    repeat(8) { chunk.writeByte((start + it).toByte()) }
                    chunk.resetForRead()
                    stream.append(chunk)
                }
                test(stream, pool)
                stream.release()
            }
        }
    }

    @Test
    fun whatTheBlockKeptIsRefused() =
        withStream { stream, _ ->
            for (offset in listOf(1, 6)) {
                lateinit var view: ReadBuffer
                lateinit var slice: ReadBuffer
                val read =
                    stream.peekBufferScoped(offset, 4) {
                        view = this
                        slice = slice()
                        List(4) { readByte().toInt() }
                    }
                assertEquals(List(4) { offset + it }, read)
                assertFailsWith<IllegalStateException>("the view of $offset") { view.get(offset) }
                assertFailsWith<IllegalStateException>("a slice of $offset") { slice.readByte() }
            }
            assertEquals(16, stream.available())
        }

    @Test
    fun aBlockThatThrowsKeepsItsExceptionAndNoBytes() =
        withStream { stream, _ ->
            val failure = IllegalArgumentException("not a length")
            assertSame(failure, assertFailsWith<IllegalArgumentException> { stream.peekBufferScoped<Unit>(6, 4) { throw failure } })
        }

    @Test
    fun nothingIsLentAsNoBytes() =
        withStream { stream, _ ->
            lateinit var view: ReadBuffer
            repeat(2) {
                stream.peekBufferScoped(16, 4) {
                    view = this
                    assertFalse(hasRemaining())
                }
                assertFailsWith<IllegalStateException> { view.remaining() }
            }
        }

    /** The processor that collects is released, also when the source fails. */
    @Test
    fun collectingLeavesOnlyItsResult() {
        leakChecked { scope ->
            withPool(factory = scope.factory) { pool ->
                fun chunk(size: Int): PlatformBuffer =
                    pool.allocate(size.bytes).also { chunk ->
                        repeat(size) { chunk.writeByte(it.toByte()) }
                        chunk.resetForRead()
                    }
                val source = chunk(20)
                val all = BufferStream(source, chunkSize = 7.bytes).collectToBuffer(pool)
                assertEquals(List(20) { it }, List(20) { all.readByte().toInt() })
                all.freeIfNeeded()
                source.freeIfNeeded()

                val failure = IllegalStateException("the source failed")
                val failing =
                    object : BufferStream {
                        override val contentLength: Long = 8L

                        override fun forEachChunk(handler: (BufferChunk) -> Unit) {
                            handler(BufferChunk(chunk(8), isLast = false, offset = 0L))
                            throw failure
                        }
                    }
                assertSame(failure, assertFailsWith<IllegalStateException> { failing.collectToBuffer(pool) })
            }
        }
    }
}
