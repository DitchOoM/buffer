package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** The bytes a UTF-16 code unit takes under a text policy: a range with an average, in order or refused. */
class CharWidthTest {
    @Test
    fun everyBuiltInUtf8PolicyReportsTheUtf8Width() {
        for (policy in listOf<TextPolicy<*, *>>(Utf8.Lenient, Utf8.Strict, Utf8.Checked)) {
            assertSame(CharWidth.Utf8, policy.charWidth)
        }
        assertEquals(1, CharWidth.Utf8.min)
        assertEquals(3, CharWidth.Utf8.max)
        assertEquals(11, CharWidth.Utf8.likelyTenths)
    }

    @Test
    fun aCustomPolicyReportsWhatItsEncoderSaysAndOtherwiseNothingIsKnown() {
        val silent =
            object : TextEncoder {
                override fun encodeInto(
                    buffer: WriteBuffer,
                    text: CharSequence,
                ): Int = 0
            }
        val decoder =
            object : TextDecoder {
                override fun decodeFrom(
                    buffer: ReadBuffer,
                    length: Int,
                ): String = ""
            }
        assertSame(CharWidth.Unbounded, TextPolicy.custom(silent, decoder).charWidth)
        val declared = CharWidth(min = 2, max = 2, likelyTenths = 20)
        val fixed =
            object : TextEncoder by silent {
                override val charWidth: CharWidth = declared
            }
        assertSame(declared, TextPolicy.custom(fixed, decoder).charWidth)
    }

    @Test
    fun aWidthOutOfOrderIsRefusedWithItsNumbers() {
        val refused = assertFailsWith<InvalidCharWidthException> { CharWidth(min = 3, max = 2, likelyTenths = 25) }
        assertEquals(listOf(3, 2, 25), listOf(refused.min, refused.max, refused.likelyTenths))
        assertFailsWith<InvalidCharWidthException> { CharWidth(min = 1, max = 3, likelyTenths = 9) }
        assertFailsWith<InvalidCharWidthException> { CharWidth(min = 1, max = 3, likelyTenths = 31) }
        assertFailsWith<InvalidCharWidthException> { CharWidth(min = -1, max = 3, likelyTenths = 10) }
        assertEquals(Int.MAX_VALUE, CharWidth(min = 0, max = Int.MAX_VALUE, likelyTenths = 50).max)
    }
}
