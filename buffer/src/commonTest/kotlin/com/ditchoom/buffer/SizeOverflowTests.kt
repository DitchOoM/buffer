package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Lengths whose text, or whose size rounded up, is larger than an Int are refused, never answered as a small or a negative one. */
class SizeOverflowTests {
    @Test
    fun aTextLongerThanAnIntIsRefused() {
        assertEquals(2_147_483_644, base64EncodedLength(1_610_612_733))
        assertEquals(Int.MAX_VALUE, base64EncodedLength(1_610_612_735, padded = false))
        for (bytes in listOf(1_610_612_736, Int.MAX_VALUE - 1, Int.MAX_VALUE)) {
            assertFailsWith<IllegalArgumentException>("$bytes") { base64EncodedLength(bytes) }
            assertFailsWith<IllegalArgumentException>("$bytes, no padding") { base64EncodedLength(bytes, padded = false) }
        }
        assertFailsWith<IllegalArgumentException> { base64EncodedLength(1_610_612_734) }
        assertFailsWith<IllegalArgumentException> { base64EncodedLength(1_600_000_000, lineLength = 4) }
        assertEquals(4 + 2 + 4, base64EncodedLength(6, lineLength = 4, lineSeparatorLength = 2))
        assertEquals(0, base64EncodedLength(0, lineLength = 4))
    }
}
