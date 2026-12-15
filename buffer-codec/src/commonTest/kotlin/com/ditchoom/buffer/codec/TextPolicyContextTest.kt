package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.writeText
import kotlin.test.Test
import kotlin.test.assertSame

class TextPolicyContextTest {
    @Test
    fun aContextWithNoPolicyIsStrictBothWays() {
        assertSame(Utf8.Strict, DecodeContext.Empty.textPolicy())
        assertSame(Utf8.Strict, EncodeContext.Empty.textPolicy())
    }

    @Test
    fun aProtocolSetsItOnceForBothDirections() {
        assertSame(Utf8.Lenient, DecodeContext.Empty.with(TextPolicyKey, Utf8.Lenient).textPolicy())
        assertSame(Utf8.Lenient, EncodeContext.Empty.with(TextPolicyKey, Utf8.Lenient).textPolicy())
    }

    @Test
    fun theContextPolicyDrivesTheWrite() {
        val lone = "a" + Char(0xD800)
        val buffer = BufferFactory.Default.allocate(16.bytes)
        val lenient = EncodeContext.Empty.with(TextPolicyKey, Utf8.Lenient)
        buffer.writeText(lone, lenient.textPolicy())
        kotlin.test.assertEquals(4, buffer.position())
        kotlin.test.assertFailsWith<com.ditchoom.buffer.MalformedTextException.UnpairedSurrogate> {
            buffer.writeText(lone, EncodeContext.Empty.textPolicy())
        }
    }
}
