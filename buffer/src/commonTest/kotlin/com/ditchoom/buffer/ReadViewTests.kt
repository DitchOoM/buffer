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

    private fun factories() = listOf(BufferFactory.Default, BufferFactory.managed())

    private fun text(
        factory: BufferFactory,
        value: String,
        pad: Int,
    ): PlatformBuffer {
        val encoded = value.encodeToByteArray()
        val buffer = factory.allocate((pad + encoded.size + pad).bytes)
        for (i in 0 until pad) buffer.writeByte(0x7F)
        for (b in encoded) buffer.writeByte(b)
        for (i in 0 until pad) buffer.writeByte(0x7F)
        buffer.resetForRead()
        return buffer
    }

    @Test
    fun aSliceEndsWithTheScopeAndSoDoesASliceOfIt() {
        val base = base()
        val view = ReadView()
        var kept: ReadBuffer = ReadBuffer.EMPTY_BUFFER
        var keptOfSlice: ReadBuffer = ReadBuffer.EMPTY_BUFFER
        var keptRange: ReadBuffer = ReadBuffer.EMPTY_BUFFER
        view.over(base, 4, 12) {
            kept = it.slice()
            keptOfSlice = kept.slice(1, 3)
            keptRange = it.slice(2, 4)
            assertEquals(4, kept.readByte().toInt())
            assertEquals(5, keptOfSlice.readByte().toInt())
            assertEquals(6, keptRange.readByte().toInt())
        }
        assertFailsWith<ViewGone> { kept.readByte() }
        assertFailsWith<ViewGone> { kept.remaining() }
        assertFailsWith<ViewGone> { keptOfSlice.readByte() }
        assertFailsWith<ViewGone> { keptRange.readInt() }
        // A later scope does not bring an older scope's slice back.
        view.over(base, 4, 12) {
            assertFailsWith<ViewGone> { kept.readByte() }
        }
    }

    @Test
    fun writingAViewCopiesItsUnreadBytesAndLeavesTheBaseAlone() {
        for (source in factories()) {
            for (target in factories()) {
                val base = source.allocate(32.bytes)
                for (i in 0 until 32) base.writeByte(i.toByte())
                base.resetForRead()
                base.position(5)
                val out = target.allocate(32.bytes)
                out.writeByte(99)
                ReadView().over(base, 8, 12) {
                    it.readInt() // the copy starts at the view's cursor, not at 0
                    out.write(it)
                    assertEquals(0, it.remaining())
                }
                out.resetForRead()
                assertEquals(9, out.remaining())
                assertEquals(99, out.readByte().toInt())
                for (i in 12 until 20) assertEquals(i, out.readByte().toInt(), "$source -> $target")
                assertEquals(5, base.position(), "the base cursor never moves")
            }
        }
    }

    @Test
    fun writingALongViewCopiesEveryByteAtEverySizeAroundTheBulkThreshold() {
        for (source in factories()) {
            for (target in factories()) {
                for (length in intArrayOf(1, 31, 32, 33, 64, 65, 1000, 4096)) {
                    val base = source.allocate((length + 16).bytes)
                    for (i in 0 until length + 16) base.writeByte((i * 7).toByte())
                    base.resetForRead()
                    val out = target.allocate((length + 8).bytes)
                    out.writeByte(99)
                    ReadView().over(base, 5, length) { out.write(it) }
                    assertEquals(1 + length, out.position(), "$source -> $target $length")
                    assertEquals(length + 8, out.limit(), "the target limit never moves")
                    out.resetForRead()
                    assertEquals(99, out.readByte().toInt())
                    for (i in 0 until length) {
                        assertEquals(((5 + i) * 7).toByte(), out.readByte(), "$source -> $target $length at $i")
                    }
                }
            }
        }
    }

    @Test
    fun longRangesReadAndDecodeAtEverySizeAroundTheBulkThresholds() {
        for (factory in factories()) {
            for (length in intArrayOf(1, 15, 16, 17, 33, 100, 5000)) {
                val expected = CharArray(length) { 'a' + (it % 26) }.concatToString()
                val base = text(factory, expected, 5)
                ReadView().over(base, 5, length) {
                    assertEquals(expected, it.readText(length), "$factory text $length")
                    it.resetForRead()
                    val bytes = it.readByteArray(length)
                    for (i in 0 until length) assertEquals(expected[i].code.toByte(), bytes[i], "$factory bytes $length at $i")
                }
                assertEquals(0, base.position(), "the base cursor never moves")
            }
        }
    }

    @Test
    fun writingAViewThatDoesNotFitWritesNothing() {
        val base = base()
        val out = BufferFactory.Default.allocate(4.bytes)
        ReadView().over(base, 0, 8) {
            assertFailsWith<BufferOverflowException> { out.write(it) }
            assertEquals(8, it.remaining())
        }
        assertEquals(0, out.position())
    }

    @Test
    fun readIntoAndReadByteArrayCopyTheRangeFromEveryKindOfBase() {
        for (factory in factories()) {
            val base = factory.allocate(64.bytes)
            for (i in 0 until 64) base.writeByte(i.toByte())
            base.resetForRead()
            ReadView().over(base, 5, 40) {
                it.position(3)
                val out = ByteArray(24)
                it.readInto(out, 2, 20)
                for (i in 0 until 20) assertEquals((8 + i).toByte(), out[2 + i], "$factory at $i")
                assertEquals(0, out[0].toInt())
                assertEquals(23, it.position())
                val rest = it.readByteArray(17)
                for (i in 0 until 17) assertEquals((28 + i).toByte(), rest[i], "$factory rest at $i")
            }
            assertEquals(0, base.position())
        }
    }

    @Test
    fun readTextDecodesTheRangeFromEveryKindOfBase() {
        val samples =
            listOf("", "a", "hello", "a\uFFFDb (a real replacement character)", "h\u00E9llo \u4E16\u754C \uD83D\uDE00", "x".repeat(70_000))
        for (factory in factories()) {
            for (sample in samples) {
                val base = text(factory, sample, 3)
                val length = sample.encodeToByteArray().size
                val view = ReadView()
                view.over(base, 3, length) {
                    assertEquals(sample, it.readText(length))
                    assertEquals(0, it.remaining())
                }
                // A prefix, read after a part of the range was consumed.
                if (length >= 5 && sample.length == length) {
                    view.over(base, 3, length) {
                        it.position(2)
                        assertEquals(sample.substring(2, 5), it.readText(3))
                        assertEquals(5, it.position())
                    }
                }
                assertEquals(0, base.position())
            }
        }
    }

    @Test
    fun readTextOfBadBytesIsAtomicStrictAndSubstitutedLenient() {
        for (factory in factories()) {
            val base = factory.allocate(16.bytes)
            for (b in listOf(0x61, 0xFF, 0x62)) base.writeByte(b.toByte())
            base.resetForRead()
            ReadView().over(base, 0, 3) {
                assertFailsWith<MalformedTextException> { it.readText(3) }
                assertEquals(0, it.position(), "a rejected read consumes nothing")
                assertEquals("a\uFFFDb", it.readText(3, Utf8.Lenient))
                assertEquals(3, it.position())
            }
        }
    }

    @Test
    fun readTextPastTheRangeUnderflows() {
        ReadView().over(text(BufferFactory.Default, "abcdef", 0), 0, 4) {
            assertFailsWith<BufferUnderflowException> { it.readText(5) }
            assertEquals("abcd", it.readText(4))
        }
    }
}
