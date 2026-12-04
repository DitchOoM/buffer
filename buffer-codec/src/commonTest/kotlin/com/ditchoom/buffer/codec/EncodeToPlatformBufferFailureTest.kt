package com.ditchoom.buffer.codec

import com.ditchoom.buffer.WriteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `encodeToPlatformBuffer` grows and retries only on [com.ditchoom.buffer.BufferOverflowException].
 * An encoder's own [IllegalArgumentException] is the encoder's verdict and escapes on the first
 * attempt, as does a negative seek (a caller's arithmetic bug); a seek past the limit is an overflow
 * on every platform, so it still grows.
 */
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
    fun aSeekPastTheLimitGrowsAndRetries() {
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

                override fun sizeHint(
                    value: Int,
                    context: EncodeContext,
                ): Int = 1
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
}
