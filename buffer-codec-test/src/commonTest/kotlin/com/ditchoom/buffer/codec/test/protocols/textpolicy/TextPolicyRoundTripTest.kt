package com.ditchoom.buffer.codec.test.protocols.textpolicy

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class TextPolicyRoundTripTest {
    // Runtime-constructed: Kotlin/JS clean builds mangle unpaired-surrogate literals to '?'.
    private val loneHigh = Char(0xD800).toString()

    @Test
    fun wellFormedRoundTripsThroughAllTiers() {
        val original = TextPolicyMessage(topic = "a/b", note = "café ☕", payload = "data")
        val buffer = BufferFactory.Default.allocate(128.bytes)
        TextPolicyMessageCodec.encode(buffer, original, EncodeContext.Empty)
        buffer.resetForRead()
        assertEquals(original, TextPolicyMessageCodec.decode(buffer, DecodeContext.Empty))
    }

    @Test
    fun fieldPinnedStrictThrowsTypedOnIllFormedInput() {
        val bad = TextPolicyMessage(topic = "a$loneHigh", note = "n", payload = "p")
        val buffer = BufferFactory.Default.allocate(128.bytes)
        assertFailsWith<MalformedTextException.UnpairedSurrogate> {
            TextPolicyMessageCodec.encode(buffer, bad, EncodeContext.Empty)
        }
    }

    @Test
    fun fieldPinnedProviderLenientSubstitutes() {
        val original = TextPolicyMessage(topic = "t", note = "n$loneHigh", payload = "p")
        val buffer = BufferFactory.Default.allocate(128.bytes)
        TextPolicyMessageCodec.encode(buffer, original, EncodeContext.Empty)
        buffer.resetForRead()
        val decoded = TextPolicyMessageCodec.decode(buffer, DecodeContext.Empty)
        assertEquals("n�", decoded.note, "provider-pinned Lenient substitutes U+FFFD")
    }

    @Test
    fun unpinnedFieldIsStrict() {
        val bad = TextPolicyMessage(topic = "t", note = "n", payload = "p$loneHigh")
        // Utf8.Strict, fixed at compile time: ill-formed payload fails the encode.
        assertFailsWith<MalformedTextException.UnpairedSurrogate> {
            TextPolicyMessageCodec.encode(BufferFactory.Default.allocate(128.bytes), bad, EncodeContext.Empty)
        }
    }
}
