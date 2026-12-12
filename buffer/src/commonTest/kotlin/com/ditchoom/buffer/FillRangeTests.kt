package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** `fill(index, length, value)` writes exactly `[index, index + length)` and moves no position, on every factory and view. */
class FillRangeTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "shared" to BufferFactory.shared(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun forEachBuffer(block: (String, PlatformBuffer) -> Unit) {
        for ((name, factory) in factories) {
            for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
                val whole = factory.allocate((SIZE + 16).bytes, order)
                try {
                    block("$name($order)", whole)
                    whole.position(0)
                    whole.setLimit(whole.capacity)
                    block("$name($order) view", whole.slice(8, SIZE, order))
                } finally {
                    whole.freeNativeMemory()
                }
            }
        }
    }

    private fun clear(buffer: PlatformBuffer) {
        buffer.setLimit(buffer.capacity)
        for (i in 0 until buffer.capacity) buffer[i] = SENTINEL
    }

    @Test
    fun onlyTheRangeIsWrittenAndNoPositionMoves() =
        forEachBuffer { name, buffer ->
            for (value in listOf<Byte>(0, 1, 0x7F, -1, -128)) {
                for ((index, length) in listOf(
                    0 to 0,
                    0 to 1,
                    3 to 5,
                    3 to 8,
                    3 to 9,
                    1 to 17,
                    8 to 40,
                    SIZE - 3 to 3,
                    SIZE to 0,
                    0 to SIZE,
                )) {
                    clear(buffer)
                    buffer.position(11)
                    val limit = buffer.limit()
                    val result = buffer.fill(index, length, value)
                    assertEquals(11, buffer.position(), "$name: position after fill($index, $length)")
                    assertEquals(limit, buffer.limit(), "$name: limit after fill($index, $length)")
                    assertEquals(true, result === buffer, "$name: chains")
                    for (i in 0 until buffer.capacity) {
                        val expected = if (i in index until index + length) value else SENTINEL
                        assertEquals(expected, buffer[i], "$name fill($index, $length, $value): byte $i")
                    }
                }
            }
        }

    @Test
    fun aRangeOutsideZeroToLimitThrowsAndWritesNothing() =
        forEachBuffer { name, buffer ->
            clear(buffer)
            buffer.setLimit(buffer.capacity - 4)
            val limit = buffer.limit()
            for ((index, length) in listOf(
                -1 to 2,
                0 to -1,
                limit - 3 to 4,
                limit + 1 to 0,
                limit to 1,
                Int.MAX_VALUE to 1,
                1 to Int.MAX_VALUE,
            )) {
                assertFailsWith<BufferOverflowException>("$name: fill($index, $length)") { buffer.fill(index, length, 1) }
            }
            buffer.setLimit(buffer.capacity)
            for (i in 0 until buffer.capacity) assertEquals(SENTINEL, buffer[i], "$name: byte $i untouched")
        }

    private companion object {
        const val SIZE = 64
        const val SENTINEL: Byte = 0x55
    }
}
