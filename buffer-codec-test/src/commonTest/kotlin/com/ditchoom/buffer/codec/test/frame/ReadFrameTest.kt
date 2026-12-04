package com.ditchoom.buffer.codec.test.frame

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Frame
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.readFrame
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * `[length u8][UTF-8]`, where length 0 is "no name": a codec whose decoded value is legitimately null.
 * A nullable `readFrame` could not tell that frame from "not enough bytes yet", and dropped it.
 */
private object OptionalName : Codec<String?> {
    override fun encode(
        buffer: WriteBuffer,
        value: String?,
        context: EncodeContext,
    ) {
        val bytes = value.orEmpty().encodeToByteArray()
        buffer.writeByte(bytes.size.toByte())
        buffer.writeBytes(bytes)
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): String? {
        val length = buffer.readUnsignedByte().toInt()
        return if (length == 0) null else buffer.readString(length, Charset.UTF8)
    }

    override fun peekFrameSize(
        stream: StreamProcessor,
        baseOffset: Int,
    ): PeekResult {
        if (stream.available() - baseOffset < 1) return PeekResult.NeedsMoreData
        val total = 1 + (stream.peekByte(baseOffset).toInt() and 0xFF)
        return if (stream.available() - baseOffset >= total) PeekResult.Complete(total) else PeekResult.NeedsMoreData
    }
}

class ReadFrameTest {
    private fun streamOf(vararg bytes: Int): StreamProcessor {
        val stream = StreamProcessor.create(BufferPool(), ByteOrder.BIG_ENDIAN)
        if (bytes.isNotEmpty()) {
            val buf = BufferFactory.Default.allocate(bytes.size, ByteOrder.BIG_ENDIAN)
            for (b in bytes) buf.writeByte(b.toByte())
            buf.resetForRead()
            stream.append(buf)
        }
        return stream
    }

    @Test
    fun aFrameThatDecodesToNullIsAValueNotMissingBytes() {
        val stream = streamOf(0x00, 0x02, 'h'.code, 'i'.code)
        try {
            assertEquals(Frame.Value(null), OptionalName.readFrame(stream))
            assertEquals(Frame.Value("hi"), OptionalName.readFrame(stream))
            assertSame(Frame.NeedsMoreData, OptionalName.readFrame(stream))
        } finally {
            stream.release()
        }
    }

    @Test
    fun aFrameCutShortNeedsMoreDataAndConsumesNothing() {
        val stream = streamOf(0x02, 'h'.code)
        try {
            assertSame(Frame.NeedsMoreData, OptionalName.readFrame(stream))
            assertEquals(2, stream.available())
        } finally {
            stream.release()
        }
    }

    @Test
    fun theScopedFormRunsItsBlockWhileTheFramesBytesAreHeld() {
        val stream = streamOf(0x02, 'h'.code, 'i'.code)
        try {
            assertEquals(Frame.Value(2), OptionalName.readFrame(stream) { it?.length })
            assertEquals(0, stream.available())
        } finally {
            stream.release()
        }
    }
}
