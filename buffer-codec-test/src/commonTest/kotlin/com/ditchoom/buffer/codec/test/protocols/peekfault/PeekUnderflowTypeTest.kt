package com.ditchoom.buffer.codec.test.protocols.peekfault

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** A generated peek answers "needs more data" for a buffer underflow, and for nothing else. */
class PeekUnderflowTypeTest {
    private fun streamOf(vararg bytes: Int): StreamProcessor {
        val stream = StreamProcessor.create(BufferPool(), ByteOrder.BIG_ENDIAN)
        val buf = BufferFactory.Default.allocate(bytes.size, ByteOrder.BIG_ENDIAN)
        for (b in bytes) buf.writeByte(b.toByte())
        buf.resetForRead()
        stream.append(buf)
        return stream
    }

    @Test
    fun aLengthCodecsOwnIndexBugEscapesThePeek() {
        val stream = streamOf(0x01, 0x05)
        try {
            assertFailsWith<IndexOutOfBoundsException> { FaultyFramedCodec.peekFrameSize(stream) }
        } finally {
            stream.release()
        }
    }

    @Test
    fun aPrefixCutShortNeedsMoreData() {
        val stream = streamOf(0x00)
        try {
            assertEquals(PeekResult.NeedsMoreData, TwoByteFramedCodec.peekFrameSize(stream))
        } finally {
            stream.release()
        }
    }

    @Test
    fun aWholePrefixSizesTheFrame() {
        val stream = streamOf(0x00, 0x01, 0x07)
        try {
            assertEquals(PeekResult.Complete(3), TwoByteFramedCodec.peekFrameSize(stream))
        } finally {
            stream.release()
        }
    }
}
