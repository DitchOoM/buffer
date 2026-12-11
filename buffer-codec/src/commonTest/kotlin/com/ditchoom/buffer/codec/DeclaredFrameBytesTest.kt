package com.ditchoom.buffer.codec

import com.ditchoom.buffer.bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class DeclaredFrameBytesTest {
    @Test
    fun totalsInsideIntRangeAreExact() {
        assertEquals(0, declaredFrameBytes(0.bytes, 0L))
        assertEquals(9, declaredFrameBytes(9.bytes, 0L))
        assertEquals(Int.MAX_VALUE, declaredFrameBytes(6.bytes, Int.MAX_VALUE - 6L))
        assertEquals(Int.MAX_VALUE, declaredFrameBytes(0.bytes, Int.MAX_VALUE.toULong()))
    }

    @Test
    fun aTotalOnePastIntMaxIsRejectedWithTheExactDeclaration() {
        val thrown = assertFailsWith<FrameTooLargeException> { declaredFrameBytes(6.bytes, Int.MAX_VALUE - 5L) }
        assertEquals(Int.MAX_VALUE + 1L, thrown.declaredBytes)
        assertEquals(Int.MAX_VALUE.bytes, thrown.maxBytes)
    }

    @Test
    fun declarationsThatWouldWrapAnIntAreRejected() {
        for (declared in listOf(1L shl 31, (1L shl 32) - 1, (1L shl 32) + 3)) {
            val thrown = assertFailsWith<FrameTooLargeException> { declaredFrameBytes(9.bytes, declared) }
            assertEquals(9 + declared, thrown.declaredBytes)
        }
    }

    @Test
    fun negativeDeclarationsAreRejected() {
        val thrown = assertFailsWith<FrameTooLargeException> { declaredFrameBytes(4.bytes, -1L) }
        assertEquals(-1L, thrown.declaredBytes)
    }

    @Test
    fun hugeDeclarationsSaturateInsteadOfWrapping() {
        fun rejected(block: () -> Int): Long = assertFailsWith<FrameTooLargeException> { block() }.declaredBytes
        assertEquals(Long.MAX_VALUE, rejected { declaredFrameBytes(9.bytes, Long.MAX_VALUE) })
        assertEquals(Long.MAX_VALUE, rejected { declaredFrameBytes(9.bytes, ULong.MAX_VALUE) })
        assertEquals(Long.MAX_VALUE, rejected { declaredFrameBytes(0.bytes, 1uL shl 63) })
    }
}
