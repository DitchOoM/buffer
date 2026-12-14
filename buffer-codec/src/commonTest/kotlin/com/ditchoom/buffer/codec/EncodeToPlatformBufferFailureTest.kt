package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.SegmentsGone
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.openSegmentCount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `encodeToPlatformBuffer` grows and retries only on [com.ditchoom.buffer.BufferOverflowException].
 * An encoder's own [IllegalArgumentException] is the encoder's verdict and escapes on the first
 * attempt, as does a negative seek (a caller's arithmetic bug); a seek past the limit is an overflow
 * on every platform, so an exact-sized encoder that does it grows. An unknown-size encoder is
 * never re-encoded: it writes into pooled links once.
 */
@OptIn(InternalBufferApi::class)
class EncodeToPlatformBufferFailureTest {
    @Test
    fun anEncodersOwnIllegalArgumentExceptionEscapesOnTheFirstAttempt() {
        var attempts = 0
        val rejecting =
            object : Encoder<Int> {
                override fun encode(
                    buffer: WriteBuffer,
                    value: Int,
                    context: EncodeContext,
                ) {
                    attempts++
                    // A retry means the rejection was mistaken for an overflow: fail loudly and
                    // cheaply instead of letting the loop double toward its 1 GiB ceiling.
                    if (attempts > 1) throw AssertionError("encode retried after its own rejection")
                    throw IllegalArgumentException("value $value is not encodable")
                }
            }
        val thrown = assertFailsWith<IllegalArgumentException> { rejecting.encodeToPlatformBuffer(7) }
        assertEquals("value 7 is not encodable", thrown.message)
        assertEquals(1, attempts)
    }

    @Test
    fun anExactSizedEncoderThatSeeksPastItsDeclaredSizeGrowsAndRetries() {
        val skipping =
            object : Encoder<Int> {
                override fun encode(
                    buffer: WriteBuffer,
                    value: Int,
                    context: EncodeContext,
                ) {
                    buffer.position(buffer.position() + value)
                    buffer.writeByte(1)
                }

                override fun wireSize(
                    value: Int,
                    context: EncodeContext,
                ): WireSize = WireSize.exact(1.bytes)
            }
        val encoded = skipping.encodeToPlatformBuffer(100)
        assertEquals(101, encoded.remaining())
        encoded.freeNativeMemory()
    }

    @Test
    fun aNegativeSeekEscapesOnTheFirstAttempt() {
        var attempts = 0
        val rewinding =
            object : Encoder<Int> {
                override fun encode(
                    buffer: WriteBuffer,
                    value: Int,
                    context: EncodeContext,
                ) {
                    attempts++
                    if (attempts > 1) throw AssertionError("encode retried after a negative seek")
                    buffer.position(buffer.position() - value)
                }
            }
        assertFailsWith<IllegalArgumentException> { rewinding.encodeToPlatformBuffer(1) }
        assertEquals(1, attempts)
    }

    @Test
    fun anUnknownSizeEncoderRunsOnceWhateverItsSize() {
        for (size in listOf(1, 64, 8 * 1024, 65 * 1024, 1 shl 20)) {
            var attempts = 0
            val unknown =
                object : Encoder<Int> {
                    override fun encode(
                        buffer: WriteBuffer,
                        value: Int,
                        context: EncodeContext,
                    ) {
                        attempts++
                        repeat(value) { buffer.writeByte((it % 251).toByte()) }
                    }
                }
            val encoded = unknown.encodeToPlatformBuffer(size)
            assertEquals(1, attempts)
            assertEquals(size, encoded.remaining())
            assertEquals(size, encoded.capacity)
            assertEquals(((size - 1) % 251).toByte(), encoded[size - 1])
            encoded.freeNativeMemory()
        }
    }

    @Test
    fun anUnknownSizeEncodersFailureEscapesOnTheFirstAttempt() {
        var attempts = 0
        val failing =
            object : Encoder<Int> {
                override fun encode(
                    buffer: WriteBuffer,
                    value: Int,
                    context: EncodeContext,
                ) {
                    attempts++
                    repeat(20_000) { buffer.writeByte(1) }
                    throw IllegalStateException("late failure")
                }
            }
        assertFailsWith<IllegalStateException> { failing.encodeToPlatformBuffer(1) }
        assertFailsWith<IllegalStateException> { failing.encodeToSegments(1) }
        assertEquals(2, attempts)
    }

    @Test
    fun encodedSegmentsHoldTheValueAcrossRunsAndRefuseUseAfterClose() {
        val writing =
            object : Encoder<Int> {
                override fun encode(
                    buffer: WriteBuffer,
                    value: Int,
                    context: EncodeContext,
                ) {
                    repeat(value) { buffer.writeByte((it % 251).toByte()) }
                }
            }
        val open = openSegmentCount()
        val segments = writing.encodeToSegments(30_000, pool = BufferPool(ThreadingMode.MultiThreaded, defaultBufferSize = 8.KiB))
        assertEquals(30_000, segments.size.inWholeBytes.toInt())
        var runs = 0
        val flat = BufferFactory.managed().allocate(30_000.bytes)
        segments.forEachRun {
            runs++
            flat.write(it)
        }
        assertEquals(true, runs > 1, "a pool of 8 KiB links holds 30 000 bytes in several runs")
        flat.resetForRead()
        assertEquals((29_999 % 251).toByte(), flat[29_999])
        segments.close()
        segments.close()
        assertEquals(open, openSegmentCount())
        assertFailsWith<SegmentsGone> { segments.forEachRun { } }
        assertFailsWith<SegmentsGone> { segments.size }
    }
}
