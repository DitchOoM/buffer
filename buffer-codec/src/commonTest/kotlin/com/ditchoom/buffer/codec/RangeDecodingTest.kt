package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.withPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

/** The range drives decoding: wait for the minimum, refuse past the maximum before buffering, join what straddles chunks. */
class RangeDecodingTest {
    private val codec = LengthPrefixedStringCodec(WireSize.between(3.bytes, 22.bytes))

    private fun frame(
        declared: Int,
        body: String,
    ): ByteArray = byteArrayOf((declared shr 8).toByte(), declared.toByte()) + body.encodeToByteArray()

    private fun chunk(
        array: ByteArray,
        from: Int = 0,
        to: Int = array.size,
    ): ReadBuffer = BufferFactory.managed().wrap(array.copyOfRange(from, to))

    @Test
    fun nothingIsTriedBeforeTheMinimumHasArrived() =
        withPool { pool ->
            val processor = StreamProcessor.create(pool)
            // The range's minimum is 3 bytes (2 of prefix, 1 of body): two bytes are a fragment, not a frame.
            processor.append(chunk(frame(5, ""), 0, 2))
            assertNull(codec.readFrameWithinRange<String, _>(processor))
            assertEquals(2, processor.available())
        }

    @Test
    fun aWholeFrameDecodes() =
        withPool { pool ->
            val processor = StreamProcessor.create(pool)
            processor.append(chunk(frame(5, "hello")))
            assertEquals("hello", codec.readFrameWithinRange<String, _>(processor))
            assertEquals(0, processor.available())
        }

    @Test
    fun aFrameSplitAcrossChunksIsJoinedBeforeTheDecode() =
        withPool { pool ->
            val processor = StreamProcessor.create(pool)
            val whole = frame(11, "hello world")
            processor.append(chunk(whole, 0, 5))
            assertNull(codec.readFrameWithinRange<String, _>(processor))
            processor.append(chunk(whole, 5))
            assertEquals("hello world", codec.readFrameWithinRange<String, _>(processor))
        }

    @Test
    fun aLengthPastTheMaximumIsRejectedBeforeItsBodyIsBuffered() =
        withPool { pool ->
            val processor = StreamProcessor.create(pool)
            // Declares 40 bytes of body against a maximum of 20; only the prefix and one byte have arrived.
            processor.append(chunk(frame(40, "x")))
            val rejected = assertFailsWith<FrameTooLargeException> { codec.readFrameWithinRange<String, _>(processor) }
            assertEquals(42L, rejected.declaredBytes)
            assertEquals(22.bytes, rejected.maxBytes)
        }

    @Test
    fun theContextCeilingStillAppliesWhenItIsTighterThanTheRange() =
        withPool { pool ->
            val processor = StreamProcessor.create(pool)
            processor.append(chunk(frame(10, "0123456789")))
            val tight = DecodeContext.Empty.with(MaxFrameBytesKey, 8.bytes)
            assertEquals(
                8.bytes,
                assertFailsWith<FrameTooLargeException> { codec.readFrameWithinRange<String, _>(processor, tight) }.maxBytes,
            )
        }

    @Test
    fun aLengthUnderTheMinimumIsRejectedTyped() =
        withPool { pool ->
            val processor = StreamProcessor.create(pool)
            processor.append(chunk(frame(0, "x")))
            val rejected = assertFailsWith<FrameBelowMinimumException> { codec.readFrameWithinRange<String, _>(processor) }
            assertEquals(2L.bytes, rejected.declaredBytes)
            assertEquals(3.bytes, rejected.min)
        }

    @Test
    fun anOpenEndedCodecIsLimitedByTheContextCeilingAlone() =
        withPool { pool ->
            val open = LengthPrefixedStringCodec(WireSize.atLeast(3.bytes))
            val processor = StreamProcessor.create(pool)
            processor.append(chunk(frame(30, "x")))
            val rejected =
                assertFailsWith<FrameTooLargeException> {
                    open.readFrameWithinRange<String, _>(processor, DecodeContext.Empty.with(MaxFrameBytesKey, 16.bytes))
                }
            assertEquals(16.bytes, rejected.maxBytes)
        }
}
