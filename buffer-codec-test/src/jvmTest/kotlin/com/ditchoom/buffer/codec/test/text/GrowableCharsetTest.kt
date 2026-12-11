package com.ditchoom.buffer.codec.test.text

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.LengthPrefixedListEncoder
import com.ditchoom.buffer.codec.UnsignedVarIntCodec
import com.ditchoom.buffer.text.writeString
import kotlin.test.Test
import kotlin.test.assertEquals

/** JVM only: Linux native encodes no charset but UTF-8. */
class GrowableCharsetTest {
    private object Latin1 : Encoder<String> {
        override fun encode(
            buffer: WriteBuffer,
            value: String,
            context: EncodeContext,
        ) {
            buffer.writeString(value, Charset.ISOLatin1)
        }
    }

    /** A writer that grows has less room left than the text needs, and takes it all the same. */
    @Test
    fun textInAnotherCharsetGrowsTheEncodersBuffer() {
        val out = BufferFactory.Default.allocate(1024.bytes)
        LengthPrefixedListEncoder.encode(
            out,
            BufferFactory.Default,
            UnsignedVarIntCodec,
            listOf("x".repeat(600)),
            Latin1,
            EncodeContext.Empty,
            initialBodyEstimate = 8,
        )
        assertEquals(602, out.position())
    }
}
