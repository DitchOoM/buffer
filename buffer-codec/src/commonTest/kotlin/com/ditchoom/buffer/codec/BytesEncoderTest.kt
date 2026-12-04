package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.managed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class BytesEncoderTest {
    private val factories = listOf(BufferFactory.Default, BufferFactory.managed())

    @Test
    fun bytesStatesTheRemainingCountAndCopiesWithoutMovingTheSource() {
        for (factory in factories) {
            val source = factory.allocate(8)
            source.writeBytes(byteArrayOf(9, 9, 1, 2, 3, 9, 9, 9))
            source.position(2)
            source.setLimit(5)

            assertEquals(WireSize.Exact(3), Bytes.wireSize(source, EncodeContext.Empty))
            val first = Bytes.encodeToPlatformBuffer(source, factory)
            // Rule 1: encode may run again for the same value and must write the same bytes.
            val second = Bytes.encodeToPlatformBuffer(source, factory)

            assertEquals(listOf<Byte>(1, 2, 3), first.copyToByteArray(first.remaining()).toList())
            assertEquals(listOf<Byte>(1, 2, 3), second.copyToByteArray(second.remaining()).toList())
            assertEquals(2, source.position())
            assertEquals(5, source.limit())
        }
    }

    @Test
    fun aDestinationTooSmallIsAnOverflowAndWritesNothing() {
        val source = BufferFactory.Default.allocate(4)
        source.writeBytes(byteArrayOf(1, 2, 3, 4))
        source.resetForRead()
        val destination = BufferFactory.Default.allocate(3)

        assertFailsWith<BufferOverflowException> { Bytes.encode(destination, source, EncodeContext.Empty) }
        assertEquals(0, destination.position())
        assertEquals(0, source.position())
    }
}
