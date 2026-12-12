package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `slice(offset, length)` is the absolute counterpart of `slice()`: a zero-copy view of `[offset, offset + length)`
 * by index from 0, taken without touching the source's position or limit. Run for every factory and both byte orders.
 */
class SliceRangeTests {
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
                val buffer = factory.allocate(SIZE.bytes, order)
                try {
                    for (i in 0 until SIZE) buffer.writeByte(i.toByte())
                    buffer.position(POSITION)
                    buffer.setLimit(LIMIT)
                    block("$name($order)", buffer)
                } finally {
                    buffer.freeNativeMemory()
                }
            }
        }
    }

    @Test
    fun theViewIsTheRangeByIndexAndTheSourceDoesNotMove() =
        forEachBuffer { name, buffer ->
            for ((offset, length) in listOf(0 to 5, 3 to 4, POSITION - 2 to 6, LIMIT - 4 to 4, 7 to 0, LIMIT to 0, 0 to LIMIT)) {
                val view = buffer.slice(offset, length)
                assertEquals(POSITION, buffer.position(), "$name: position unchanged by slice($offset, $length)")
                assertEquals(LIMIT, buffer.limit(), "$name: limit unchanged by slice($offset, $length)")
                assertEquals(0, view.position(), "$name: view position")
                assertEquals(length, view.limit(), "$name: view limit")
                assertEquals(length, view.remaining(), "$name: view remaining")
                for (i in 0 until length) assertEquals((offset + i).toByte(), view[i], "$name: view[$i] of slice($offset, $length)")
            }
        }

    @Test
    fun theViewInheritsTheByteOrderUnlessOneIsGiven() =
        forEachBuffer { name, buffer ->
            assertEquals(buffer.byteOrder, buffer.slice(2, 4).byteOrder, "$name: inherited")
            val other = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
            val view = buffer.slice(2, 4, other)
            assertEquals(other, view.byteOrder, "$name: explicit")
            val expected = if (other == ByteOrder.BIG_ENDIAN) 0x02030405 else 0x05040302
            assertEquals(expected, view.getInt(0), "$name: reads in the view's order")
        }

    @Test
    fun aViewOfAViewCountsFromTheViewsIndexZero() =
        forEachBuffer { name, buffer ->
            val outer = buffer.slice(4, 10)
            outer.position(3)
            val inner = outer.slice(2, 5)
            assertEquals(3, outer.position(), "$name: outer position unchanged")
            for (i in 0 until 5) assertEquals((4 + 2 + i).toByte(), inner[i], "$name: inner[$i]")
            val ofPositioned = buffer.slice().slice(1, 3)
            assertEquals(POSITION + 1, ofPositioned[0].toInt(), "$name: slice() then slice(offset, length)")
        }

    @Test
    fun writesThroughTheViewReachTheSource() =
        forEachBuffer { name, buffer ->
            val view = buffer.slice(6, 4)
            view[1] = 0x7F.toByte()
            assertEquals(0x7F, buffer[7].toInt(), "$name: set through the view")
            view.position(2)
            view.writeByte(0x55.toByte())
            assertEquals(0x55, buffer[8].toInt(), "$name: relative write through the view")
            assertEquals(POSITION, buffer.position(), "$name: source position unchanged by writes through the view")
        }

    @Test
    fun aRangeOutsideZeroToLimitThrowsAndChangesNothing() =
        forEachBuffer { name, buffer ->
            val bad =
                listOf(
                    -1 to 2,
                    0 to -1,
                    LIMIT - 3 to 4,
                    LIMIT + 1 to 0,
                    LIMIT to 1,
                    Int.MAX_VALUE to 1,
                    1 to Int.MAX_VALUE,
                    Int.MIN_VALUE to 1,
                )
            for ((offset, length) in bad) {
                assertFailsWith<BufferUnderflowException>("$name: slice($offset, $length)") { buffer.slice(offset, length) }
            }
            assertEquals(POSITION, buffer.position(), "$name: position unchanged")
            assertEquals(LIMIT, buffer.limit(), "$name: limit unchanged")
        }

    private companion object {
        const val SIZE = 32
        const val POSITION = 9
        const val LIMIT = 24
    }
}
