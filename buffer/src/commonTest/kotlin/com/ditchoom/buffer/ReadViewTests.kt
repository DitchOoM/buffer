package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A [ReadView] reads a range of its base with a cursor of its own, never moves the base, and ends with its block. */
class ReadViewTests {
    private fun base(): PlatformBuffer {
        val buffer = BufferFactory.Default.allocate(32.bytes)
        for (i in 0 until 32) buffer.writeByte(i.toByte())
        buffer.resetForRead()
        return buffer
    }

    @Test
    fun readsTheRangeFromZeroAndLeavesTheBaseAlone() {
        val base = base()
        base.position(3)
        val view = ReadView()
        view.over(base, 8, 8) {
            assertEquals(8, it.remaining())
            assertEquals(8, it.readByte().toInt())
            assertEquals(0x090A, it.readShort().toInt())
            assertEquals(0x0B0C0D0E, it.readInt())
        }
        assertEquals(3, base.position(), "the base cursor never moves")
        assertEquals(32, base.limit())
    }

    @Test
    fun twoViewsOfOneBaseHaveTheirOwnCursors() {
        val base = base()
        val a = ReadView()
        val b = ReadView()
        a.over(base, 0, 16) { x ->
            b.over(base, 0, 16) { y ->
                x.readInt()
                assertEquals(4, x.position())
                assertEquals(0, y.position())
                assertEquals(0, y.readByte().toInt())
            }
        }
    }

    @Test
    fun indexesAreRelativeToTheRangeAndBoundedByIt() {
        val base = base()
        ReadView().over(base, 10, 4) {
            assertEquals(10, it[0].toInt())
            assertEquals(13, it[3].toInt())
            assertFailsWith<BufferUnderflowException> { it[4] }
            assertFailsWith<BufferUnderflowException> { it.getInt(1) }
            it.position(4)
            assertFailsWith<BufferUnderflowException> { it.readByte() }
        }
    }

    @Test
    fun aRangeOutsideTheBaseIsRefused() {
        val base = base()
        val view = ReadView()
        assertFailsWith<IllegalArgumentException> { view.over(base, 30, 3) {} }
        assertFailsWith<IllegalArgumentException> { view.over(base, -1, 3) {} }
        // A refused range leaves the view reusable.
        view.over(base, 0, 1) { assertEquals(0, it.readByte().toInt()) }
    }

    @Test
    fun everyUseAfterTheBlockThrowsViewGone() {
        val base = base()
        val view = ReadView()
        view.over(base, 0, 8) {}
        assertFailsWith<ViewGone> { view.readByte() }
        assertFailsWith<ViewGone> { view.readLong() }
        assertFailsWith<ViewGone> { view[0] }
        assertFailsWith<ViewGone> { view.remaining() }
        assertFailsWith<ViewGone> { view.slice() }
    }

    @Test
    fun pointingAgainFromInsideTheScopeIsTyped() {
        val base = base()
        val view = ReadView()
        view.over(base, 0, 8) {
            assertFailsWith<ViewInUse> { view.over(base, 8, 8) {} }
            // The failed re-point did not disturb the live scope.
            assertEquals(0, it.readByte().toInt())
        }
        view.over(base, 8, 8) { assertEquals(8, it.readByte().toInt()) }
    }

    @Test
    fun theViewEndsWhenTheBlockThrows() {
        val view = ReadView()
        assertFailsWith<IllegalStateException> { view.over(base(), 0, 8) { error("boom") } }
        assertFailsWith<ViewGone> { view.readByte() }
        view.over(base(), 0, 8) { assertEquals(8, it.remaining()) }
    }

    @Test
    fun byteOrderIsTheBasesAndMultiByteReadsAgree() {
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val base = BufferFactory.Default.allocate(32.bytes, order)
            base.writeByte(0)
            base.writeLong(0x0102030405060708L)
            base.writeInt(0x0A0B0C0D)
            base.writeShort(0x1234)
            base.resetForRead()
            ReadView().over(base, 1, 14) {
                assertEquals(order, it.byteOrder)
                assertEquals(0x0102030405060708L, it.readLong())
                assertEquals(0x0A0B0C0D, it.readInt())
                assertEquals(0x1234, it.readShort().toInt())
                assertEquals(0, it.remaining())
            }
        }
    }

    @Test
    fun sliceBulkReadAndEqualityUseTheViewsCursor() {
        val base = base()
        ReadView().over(base, 4, 12) {
            it.position(2)
            val slice = it.slice()
            assertEquals(10, slice.remaining())
            assertEquals(6, slice.readByte().toInt())
            assertEquals(2, it.position())
            val sub = it.slice(1, 3)
            assertEquals(5, sub.readByte().toInt())
            val out = ByteArray(3)
            it.readInto(out)
            assertEquals(listOf<Byte>(6, 7, 8), out.toList())
            assertEquals(5, it.position())
            assertEquals(listOf<Byte>(9, 10), it.readByteArray(2).toList())
            it.position(2)
            val expected = base.slice(6, 10)
            assertTrue(it == expected)
            assertEquals(expected.hashCode(), it.hashCode())
        }
    }

    @Test
    fun setLimitAndResetForReadBehaveLikeABuffer() {
        ReadView().over(base(), 0, 16) {
            it.setLimit(8)
            assertEquals(8, it.remaining())
            it.position(5)
            it.resetForRead()
            assertEquals(0, it.position())
            assertEquals(5, it.limit())
            assertFailsWith<BufferOverflowException> { it.setLimit(17) }
        }
    }

    @Test
    fun oneViewPointedAtManyMessages() {
        val base = base()
        val view = ReadView()
        var sum = 0
        for (from in 0 until 28 step 4) view.over(base, from, 4) { sum += it.readInt() and 0xFF }
        // the low byte of each message's big-endian int is its from + 3
        assertEquals(3 + 7 + 11 + 15 + 19 + 23 + 27, sum)
    }
}
