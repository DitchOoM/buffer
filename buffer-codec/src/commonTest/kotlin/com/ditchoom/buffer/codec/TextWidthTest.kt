package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.CharWidth
import com.ditchoom.buffer.InvalidCharWidthException
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.TextDecoder
import com.ditchoom.buffer.TextEncoder
import com.ditchoom.buffer.TextPolicy
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Each text policy reports its own bytes per char; UTF-8 is one case, not a special one. */
class TextWidthTest {
    private fun WireSize.parts(): List<Long> =
        fold(
            exact = { listOf(it.inWholeBytes) },
            atLeast = { min, likely -> listOf(min.inWholeBytes, -1, likely.inWholeBytes) },
            atMost = { max, likely -> listOf(0, max.inWholeBytes, likely.inWholeBytes) },
            between = { min, max, likely -> listOf(min.inWholeBytes, max.inWholeBytes, likely.inWholeBytes) },
        )

    private object Utf16LikeEncoder : TextEncoder {
        override val charWidth: CharWidth = CharWidth(min = 2, max = 4, likelyTenths = 20)

        override fun encodeInto(
            buffer: WriteBuffer,
            text: CharSequence,
        ): Int {
            for (c in text) buffer.writeShort(c.code.toShort())
            return text.length * 2
        }
    }

    private object NoDecoder : TextDecoder {
        override fun decodeFrom(
            buffer: ReadBuffer,
            length: Int,
        ): String = ""
    }

    @Test
    fun everyUtf8PolicyReportsTheSameRangeAsWireSizeUtf8() {
        for (policy in listOf<TextPolicy<*, *>>(Utf8.Lenient, Utf8.Strict, Utf8.Checked)) {
            for (n in listOf(0, 1, 5, 100, 1_000_000)) {
                assertEquals(WireSize.utf8(n), WireSize.text(n, policy), "$policy, $n chars")
            }
        }
        assertEquals(listOf(100L, 300L), WireSize.utf8(100).parts().take(2))
        assertEquals(WireSize.between(5.bytes, 15.bytes, 5.bytes), WireSize.utf8(5))
    }

    @Test
    fun aCustomPolicyReportsItsOwnRange() {
        val policy = TextPolicy.custom(Utf16LikeEncoder, NoDecoder)
        assertEquals(2, policy.charWidth.min)
        assertEquals(4, policy.charWidth.max)
        assertEquals(WireSize.between(20.bytes, 40.bytes, 20.bytes), WireSize.text(10, policy))
        assertEquals(WireSize.exact(0), WireSize.text(0, policy))
    }

    @Test
    fun aTranscoderThatSaysNothingIsOpenEnded() {
        val silent =
            TextPolicy.custom(
                object : TextEncoder {
                    override fun encodeInto(
                        buffer: WriteBuffer,
                        text: CharSequence,
                    ): Int = 0
                },
                NoDecoder,
            )
        assertEquals(WireSize.atLeast(0.bytes, 10.bytes), WireSize.text(10, silent))
        assertEquals(WireSize.exact(0), WireSize.text(0, silent))
    }

    @Test
    fun theRangeHoldsEveryStringTheCodecWrites() {
        val samples =
            listOf("", "a", "hello", "héllo", "€€", "😀 emoji", "x".repeat(5_000), "中文".repeat(100))
        for (text in samples) {
            val encoded = Utf8TextCodec.encodeOwned(text)
            val size = encoded.size
            encoded.close()
            val range = WireSize.utf8(text.length)
            assertTrue(
                size >= range.min &&
                    size <=
                    range.fold(exact = { it }, atLeast = {
                        _,
                        _,
                        ->
                        ByteCount.MAX
                    }, atMost = {
                        m,
                        _,
                        ->
                        m
                    }, between = { _, m, _ -> m }),
                "${text.length} chars took $size",
            )
        }
    }

    @Test
    fun aCharWidthOutOfOrderIsATypedFailure() {
        assertEquals(3, assertFailsWith<InvalidCharWidthException> { CharWidth(min = 3, max = 2, likelyTenths = 25) }.min)
        assertFailsWith<InvalidCharWidthException> { CharWidth(min = 1, max = 3, likelyTenths = 9) }
        assertFailsWith<InvalidCharWidthException> { CharWidth(min = 1, max = 3, likelyTenths = 31) }
        assertFailsWith<InvalidCharWidthException> { CharWidth(min = -1, max = 3, likelyTenths = 10) }
    }

    @Test
    fun offThreadIsDecidedByTheRangeAlone() {
        val link = 8 * 1024
        assertEquals(false, WireSize.exact(100).shouldEncodeOffThread())
        assertEquals(false, WireSize.exact(link).shouldEncodeOffThread())
        assertEquals(true, WireSize.exact(link + 1).shouldEncodeOffThread())
        assertEquals(false, WireSize.between(1.bytes, 4.bytes).shouldEncodeOffThread())
        assertEquals(true, WireSize.between(1.bytes, (link + 1).bytes).shouldEncodeOffThread())
        assertEquals(false, WireSize.atMost(link.bytes).shouldEncodeOffThread())
        assertEquals(true, WireSize.atLeast(0.bytes).shouldEncodeOffThread())
        assertEquals(true, WireSize.Unknown.shouldEncodeOffThread())
    }
}
