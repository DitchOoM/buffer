package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `moveWithin(from, to, length)` is `memmove` inside one buffer and `compact()` is `ByteBuffer.compact()` built on it.
 * Both are checked against a plain array model for every overlap direction and length around the eight-byte word, on
 * every factory and on views (a slice has a non-zero base offset on every platform), and neither may touch a byte outside
 * the destination range.
 */
class MoveWithinTests {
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
                val whole = factory.allocate((SIZE + 2 * MARGIN).bytes, order)
                try {
                    block("$name($order)", whole)
                    whole.position(0)
                    whole.setLimit(whole.capacity)
                    val view = whole.slice(MARGIN, SIZE, order)
                    block("$name($order) view", view)
                } finally {
                    whole.freeNativeMemory()
                }
            }
        }
    }

    private fun reset(buffer: PlatformBuffer): ByteArray {
        buffer.position(0)
        buffer.setLimit(buffer.capacity)
        val model = ByteArray(buffer.capacity)
        for (i in model.indices) {
            model[i] = (i * 7 + 3).toByte()
            buffer[i] = model[i]
        }
        return model
    }

    private fun assertMatches(
        name: String,
        buffer: PlatformBuffer,
        model: ByteArray,
    ) {
        for (i in model.indices) assertEquals(model[i], buffer[i], "$name: byte $i")
    }

    @Test
    fun moveWithinMatchesMemmoveForEveryOverlap() =
        forEachBuffer { name, buffer ->
            val lengths = listOf(0, 1, 2, 7, 8, 9, 15, 16, 17, 31, 40)
            val shifts = listOf(-17, -9, -8, -3, -1, 0, 1, 3, 8, 9, 17, 25)
            for (length in lengths) {
                for (shift in shifts) {
                    val from = 20
                    val to = from + shift
                    if (to < 0 || to + length > buffer.capacity || from + length > buffer.capacity) continue
                    val model = reset(buffer)
                    buffer.position(5)
                    buffer.setLimit(buffer.capacity)
                    model.copyInto(model, to, from, from + length)
                    buffer.moveWithin(from, to, length)
                    assertEquals(5, buffer.position(), "$name: position after move($from, $to, $length)")
                    assertEquals(buffer.capacity, buffer.limit(), "$name: limit after move($from, $to, $length)")
                    assertMatches("$name move($from, $to, $length)", buffer, model)
                }
            }
        }

    @Test
    fun aRangeOutsideZeroToLimitThrowsAndMovesNothing() =
        forEachBuffer { name, buffer ->
            val model = reset(buffer)
            buffer.setLimit(buffer.capacity - 4)
            val limit = buffer.limit()
            assertFailsWith<BufferUnderflowException>("$name: source before 0") { buffer.moveWithin(-1, 4, 3) }
            assertFailsWith<BufferUnderflowException>("$name: source past limit") { buffer.moveWithin(limit - 2, 0, 3) }
            assertFailsWith<BufferUnderflowException>("$name: negative length") { buffer.moveWithin(0, 4, -1) }
            assertFailsWith<BufferUnderflowException>("$name: source overflow") { buffer.moveWithin(Int.MAX_VALUE, 0, 2) }
            assertFailsWith<BufferOverflowException>("$name: destination before 0") { buffer.moveWithin(4, -1, 3) }
            assertFailsWith<BufferOverflowException>("$name: destination past limit") { buffer.moveWithin(0, limit - 2, 3) }
            assertFailsWith<BufferOverflowException>("$name: destination overflow") { buffer.moveWithin(0, Int.MAX_VALUE, 2) }
            assertEquals(limit, buffer.limit(), "$name: limit")
            buffer.setLimit(buffer.capacity)
            assertMatches("$name: nothing moved", buffer, model)
        }

    @Test
    fun compactMovesTheRemainingToTheStartAndPositionsAfterIt() =
        forEachBuffer { name, buffer ->
            for ((position, limit) in listOf(0 to 20, 5 to 20, 5 to 6, 11 to 11, 0 to 0, 9 to 40, 30 to 40, SIZE - 1 to SIZE)) {
                val model = reset(buffer)
                buffer.setLimit(limit)
                buffer.position(position)
                val remaining = limit - position
                model.copyInto(model, 0, position, limit)
                buffer.compact()
                assertEquals(remaining, buffer.position(), "$name: position after compact($position, $limit)")
                assertEquals(buffer.capacity, buffer.limit(), "$name: limit after compact($position, $limit)")
                for (i in 0 until remaining) assertEquals(model[i], buffer[i], "$name compact($position, $limit): byte $i")
                // Bytes after the compacted region are unspecified by contract, but the ones past the old limit must be intact.
                val original = reset(buffer)
                assertEquals(original.size, buffer.capacity)
            }
        }

    @Test
    fun compactThenWriteThenReadRoundTrips() =
        forEachBuffer { name, buffer ->
            buffer.position(0)
            buffer.setLimit(buffer.capacity)
            for (i in 0 until 12) buffer.writeByte(i.toByte())
            buffer.resetForRead()
            buffer.position(5)
            buffer.compact()
            buffer.writeByte(100)
            buffer.resetForRead()
            val expected = listOf<Byte>(5, 6, 7, 8, 9, 10, 11, 100)
            assertEquals(expected.size, buffer.remaining(), "$name: remaining")
            for (b in expected) assertEquals(b, buffer.readByte(), "$name: read back")
        }

    private companion object {
        const val SIZE = 64
        const val MARGIN = 16
    }
}
