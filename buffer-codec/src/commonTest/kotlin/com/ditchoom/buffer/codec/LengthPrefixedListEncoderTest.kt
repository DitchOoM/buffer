package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

class LengthPrefixedListEncoderTest {
    /** A scratch factory that fails the test if the encoder asks it for a buffer. */
    private object NoScratch : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = false

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = fail("an empty section needs no scratch buffer")

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = fail("an empty section needs no scratch buffer")
    }

    private object Element : Encoder<Int> {
        override fun encode(
            buffer: WriteBuffer,
            value: Int,
            context: EncodeContext,
        ) {
            buffer.writeByte(value.toByte())
        }
    }

    @Test
    fun anEmptySectionIsItsZeroPrefixAloneWithNoScratch() {
        val out = BufferFactory.Default.allocate(8.bytes)
        LengthPrefixedListEncoder.encode(out, NoScratch, UnsignedVarIntCodec, emptyList<Int>(), Element, EncodeContext.Empty)
        out.resetForRead()
        assertEquals(1, out.remaining())
        assertEquals(0, out.readByte().toInt())
    }

    @Test
    fun aNonEmptySectionIsPrefixedByItsLength() {
        val out = BufferFactory.Default.allocate(8.bytes)
        LengthPrefixedListEncoder.encode(out, BufferFactory.Default, UnsignedVarIntCodec, listOf(7, 9), Element, EncodeContext.Empty)
        out.resetForRead()
        assertEquals(listOf<Byte>(2, 7, 9), List(out.remaining()) { out.readByte() })
    }
}
