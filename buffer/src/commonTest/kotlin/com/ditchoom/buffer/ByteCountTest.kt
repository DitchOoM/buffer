package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ByteCountTest {
    @Test
    fun unitsAreBinary() {
        assertEquals(1L, 1.bytes.inWholeBytes)
        assertEquals(1024L, 1.KiB.inWholeBytes)
        assertEquals(1024L * 1024, 1.MiB.inWholeBytes)
        assertEquals(1024L * 1024 * 1024, 1.GiB.inWholeBytes)
        assertEquals(5_000_000_000L, 5_000_000_000L.bytes.inWholeBytes)
        assertEquals(8L * 1024 * 1024 * 1024, 8L.GiB.inWholeBytes)
        assertEquals(ByteCount.ZERO, 0.bytes)
        assertEquals(1L, (1.KiB + 1.bytes).inWholeKiB)
        assertEquals(2L, (2.MiB + 5.KiB).inWholeMiB)
        assertEquals(3L, (3.GiB + 5.KiB).inWholeGiB)
    }

    @Test
    fun arithmetic() {
        assertEquals(1536.bytes, 1.KiB + 512.bytes)
        assertEquals(512.bytes, 1.KiB - 512.bytes)
        assertEquals(ByteCount.ZERO, 3.KiB - 3.KiB)
        assertEquals(3.KiB, 1.KiB * 3)
        assertEquals(ByteCount.ZERO, 1.KiB * 0)
        assertEquals(512.bytes, 1.KiB / 2)
        assertEquals(0.bytes, 1.bytes / 2)
    }

    @Test
    fun arithmeticSaturatesAtMax() {
        assertEquals(ByteCount.MAX, ByteCount.MAX + 1.bytes)
        assertEquals(ByteCount.MAX, ByteCount.MAX * 2)
        assertEquals(ByteCount.MAX, Long.MAX_VALUE.GiB)
        assertEquals(ByteCount.MAX, (Long.MAX_VALUE / 2 + 1).bytes + (Long.MAX_VALUE / 2 + 1).bytes)
    }

    @Test
    fun invalidOperationsThrowTypedFailuresCarryingTheirOperands() {
        assertEquals(-1L, assertFailsWith<NegativeByteCountException> { (-1).bytes }.count)
        assertEquals(-1L, assertFailsWith<NegativeByteCountException> { (-1L).MiB }.count)
        val underflow = assertFailsWith<ByteCountUnderflowException> { 1.bytes - 2.bytes }
        assertEquals(1.bytes to 2.bytes, underflow.minuend to underflow.subtrahend)
        val factor = assertFailsWith<ByteCountInvalidFactorException> { 5.bytes * -1 }
        assertEquals(5.bytes to -1, factor.operand to factor.factor)
        val negative = assertFailsWith<ByteCountInvalidDivisorException> { 5.bytes / -1 }
        assertEquals(5.bytes to -1, negative.operand to negative.divisor)
        val zero = assertFailsWith<ByteCountInvalidDivisorException> { 5.bytes / 0 }
        assertEquals(0, zero.divisor)
        assertTrue(zero is ByteCountException)
    }

    @Test
    fun comparison() {
        assertTrue(1.KiB > 1023.bytes)
        assertTrue(1.KiB == 1024.bytes)
        assertTrue(1.KiB < 1.MiB)
        assertEquals(listOf(1.bytes, 1.KiB, 1.MiB), listOf(1.MiB, 1.bytes, 1.KiB).sorted())
        assertEquals(2.KiB, 1.KiB.coerceAtLeast(2.KiB))
        assertEquals(1.KiB, 3.KiB.coerceAtMost(1.KiB))
        assertEquals(3.KiB, 3.KiB.coerceAtLeast(2.KiB))
    }

    @Test
    fun intConversion() {
        assertEquals(100, 100.bytes.toIntOrThrow())
        assertEquals(Int.MAX_VALUE, Int.MAX_VALUE.bytes.toIntOrThrow())
        val tooBig = (Int.MAX_VALUE.toLong() + 1).bytes
        val failure = assertFailsWith<ByteCountOutOfIntRangeException> { tooBig.toIntOrThrow() }
        assertEquals(tooBig, failure.bytes)
        assertEquals(Int.MAX_VALUE, tooBig.toIntClamped())
        assertEquals(7, 7.bytes.toIntClamped())
    }

    @Test
    fun toStringTable() {
        val table =
            listOf(
                0.bytes to "0 B",
                312.bytes to "312 B",
                1023.bytes to "1023 B",
                1.KiB to "1 KiB",
                (1.KiB + 512.bytes) to "1.5 KiB",
                (1.KiB + 1.bytes) to "1.0 KiB",
                (1.MiB - 1.bytes) to "1023.9 KiB",
                4.KiB + 312.bytes to "4.3 KiB",
                4.MiB to "4 MiB",
                (2.MiB + 256.KiB) to "2.2 MiB",
                1.GiB to "1 GiB",
                (1.GiB + 512.MiB) to "1.5 GiB",
                64.GiB to "64 GiB",
            )
        for ((count, text) in table) assertEquals(text, count.toString())
    }
}
