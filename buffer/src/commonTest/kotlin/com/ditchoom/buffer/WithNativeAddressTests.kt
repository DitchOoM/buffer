package com.ditchoom.buffer

import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `withNativeAddress` hands a native address of `[position, limit)` and moves nothing. Whether the address is the buffer's own
 * memory, a pinned array or a staged copy, the bytes behind it are the window's bytes. Where the address is a real pointer
 * (every platform but JS) they are read back through it.
 */
class WithNativeAddressTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "shared" to BufferFactory.shared(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun forEachWindow(block: (String, PlatformBuffer) -> Unit) {
        for ((name, factory) in factories) {
            val buffer = factory.allocate(SIZE.bytes)
            try {
                for (i in 0 until SIZE) buffer.writeByte((i + 1).toByte())
                buffer.position(POSITION)
                buffer.setLimit(LIMIT)
                block(name, buffer)
                buffer.setLimit(SIZE)
                buffer.position(2)
                val view = buffer.slice()
                view.position(POSITION)
                view.setLimit(LIMIT)
                block("$name slice", view)
            } finally {
                buffer.freeNativeMemory()
            }
        }
    }

    @Test
    fun theWindowIsThePositionToLimitBytesAndNothingMoves() =
        forEachWindow { name, buffer ->
            val position = buffer.position()
            val limit = buffer.limit()
            val expected = ByteArray(limit - position) { buffer[position + it] }
            var seen: ByteArray? = null
            val result =
                buffer.withNativeAddress { address, length ->
                    assertEquals(expected.size, length, "$name: length")
                    if (UnsafeMemory.isSupported) {
                        seen = ByteArray(length) { UnsafeMemory.getByte(address + it) }
                    }
                    "result"
                }
            assertEquals("result", result, "$name: block's value is returned")
            assertEquals(position, buffer.position(), "$name: position unchanged")
            assertEquals(limit, buffer.limit(), "$name: limit unchanged")
            seen?.let { assertEquals(expected.toList(), it.toList(), "$name: the bytes behind the address") }
        }

    @Test
    fun anEmptyWindowIsHandedOverWithLengthZero() =
        forEachWindow { name, buffer ->
            buffer.position(buffer.limit())
            val length = buffer.withNativeAddress { _, length -> length }
            assertEquals(0, length, "$name: empty window")
        }

    @Test
    fun anEmptyWindowAtTheEndOfAnArrayTouchesNoElement() {
        // Kotlin/Native pins array[offset]; at offset == size that element does not exist.
        val factories = listOf("managed" to BufferFactory.managed(), "Default" to BufferFactory.Default)
        for ((name, factory) in factories) {
            val buffer = factory.wrap(ByteArray(SIZE))
            buffer.position(SIZE)
            val length = buffer.withNativeAddress { _, length -> length }
            assertEquals(0, length, "$name: empty window at the end of the array")
            assertEquals(SIZE, buffer.position(), "$name: position unchanged")
        }
        val empty = BufferFactory.managed().allocate(0.bytes)
        assertEquals(0, empty.withNativeAddress { _, length -> length }, "zero-capacity buffer")
    }

    @Test
    fun anExceptionFromTheBlockPropagatesAndMovesNothing() =
        forEachWindow { name, buffer ->
            val position = buffer.position()
            assertFailsWith<IllegalStateException>("$name: block's exception") {
                buffer.withNativeAddress { _, _ -> error("boom") }
            }
            assertEquals(position, buffer.position(), "$name: position unchanged")
        }

    @Test
    fun theBlockMaySuspendWhenTheCallerDoes() {
        // Inlined: a call to a suspending function inside the block compiles only because the block is inline.
        suspend fun use(buffer: ReadBuffer): Int =
            buffer.withNativeAddress { _, length ->
                yieldNothing()
                length
            }
        forEachWindow { name, buffer ->
            var out = -1
            var finished = false
            val run: suspend () -> Unit = { out = use(buffer) }
            run.startCoroutine(
                Continuation(EmptyCoroutineContext) {
                    it.getOrThrow()
                    finished = true
                },
            )
            assertEquals(true, finished, "$name: the block ran to completion")
            assertEquals(buffer.remaining(), out, "$name: length through a suspending block")
        }
    }

    private suspend fun yieldNothing() {}

    private companion object {
        const val SIZE = 64
        const val POSITION = 5
        const val LIMIT = 30
    }
}
