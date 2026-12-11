package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.withBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `write(source, sourceOffset, length)` copies an absolute range of [source] to the destination's
 * position and never moves [source]: its position and limit are the same afterwards. Run for every
 * factory pair, slices and pooled wrappers on both sides, and both byte orders.
 */
class WriteSourceRangeTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "shared" to BufferFactory.shared(),
            "deterministic" to BufferFactory.deterministic(),
        )

    /** A source holding bytes `0, 1, … SOURCE_SIZE - 1` at indices `0 … SOURCE_SIZE - 1`. */
    private fun filledSource(
        factory: BufferFactory,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        val source = factory.allocate(SOURCE_SIZE.bytes, byteOrder)
        for (i in 0 until SOURCE_SIZE) source.writeByte(i.toByte())
        // A cursor that is neither 0 nor the limit, so a write that consumed or rewound it shows.
        source.position(SOURCE_POSITION)
        source.setLimit(SOURCE_LIMIT)
        return source
    }

    private fun forEachPair(block: (String, ReadBuffer, PlatformBuffer) -> Unit) {
        for ((srcName, srcFactory) in factories) {
            for ((dstName, dstFactory) in factories) {
                for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
                    val source = filledSource(srcFactory, order)
                    val destination = dstFactory.allocate(SOURCE_SIZE.bytes, ByteOrder.BIG_ENDIAN)
                    try {
                        block("$srcName($order) -> $dstName", source, destination)
                    } finally {
                        source.freeNativeMemory()
                        destination.freeNativeMemory()
                    }
                }
            }
        }
    }

    private fun assertCopied(
        name: String,
        source: ReadBuffer,
        destination: ReadWriteBuffer,
        sourceOffset: Int,
        length: Int,
    ) {
        val start = destination.position()
        destination.write(source, sourceOffset, length)
        assertEquals(SOURCE_POSITION, source.position(), "$name: source position unchanged")
        assertEquals(SOURCE_LIMIT, source.limit(), "$name: source limit unchanged")
        assertEquals(start + length, destination.position(), "$name: destination advanced by length")
        for (i in 0 until length) {
            val expected = (sourceOffset + i).toByte()
            assertEquals(expected, destination[start + i], "$name: byte $i of [$sourceOffset, +$length)")
        }
    }

    @Test
    fun copiesTheStartTheMiddleAndTheEndWithoutMovingTheSource() =
        forEachPair { name, source, destination ->
            assertCopied("$name start", source, destination, 0, 9)
            assertCopied("$name middle", source, destination, 17, 21)
            assertCopied("$name end", source, destination, SOURCE_LIMIT - 11, 11)
            assertCopied("$name empty", source, destination, SOURCE_LIMIT, 0)
        }

    @Test
    fun copiesFromSlicesAndPooledWrappers() {
        val pool = BufferPool(defaultBufferSize = SOURCE_SIZE.bytes)
        try {
            pool.withBuffer(SOURCE_SIZE.bytes) { pooled ->
                for (i in 0 until SOURCE_SIZE) pooled.writeByte(i.toByte())
                pooled.position(SOURCE_POSITION)
                pooled.setLimit(SOURCE_LIMIT)
                for ((name, factory) in factories) {
                    val destination = factory.allocate(SOURCE_SIZE.bytes)
                    try {
                        assertCopied("pooled -> $name", pooled, destination, 3, 30)
                    } finally {
                        destination.freeNativeMemory()
                    }
                }
                pool.withBuffer(SOURCE_SIZE.bytes) { pooledDestination ->
                    assertCopied("pooled -> pooled", pooled, pooledDestination, 5, 40)
                }
            }
        } finally {
            pool.clear()
        }
        for ((name, factory) in factories) {
            val parent = factory.allocate(SOURCE_SIZE.bytes)
            val destination = factory.allocate(SOURCE_SIZE.bytes)
            try {
                for (i in 0 until SOURCE_SIZE) parent.writeByte((i - SLICE_START).toByte())
                parent.position(SLICE_START)
                val slice = parent.slice()
                slice.position(SOURCE_POSITION)
                slice.setLimit(SOURCE_LIMIT)
                assertCopied("$name slice", slice, destination, 2, 25)
                val destinationSlice = destination.slice()
                assertCopied("$name slice -> slice", slice, destinationSlice, 7, 19)
            } finally {
                parent.freeNativeMemory()
                destination.freeNativeMemory()
            }
        }
    }

    @Test
    fun aRangeOutsideTheSourceThrowsUnderflowAndChangesNothing() =
        forEachPair { name, source, destination ->
            destination.position(1)
            val outside = listOf(-1 to 4, 0 to -1, SOURCE_LIMIT - 3 to 4, SOURCE_LIMIT + 1 to 0, Int.MAX_VALUE to 2)
            for ((offset, length) in outside) {
                assertFailsWith<BufferUnderflowException>("$name: [$offset, +$length)") {
                    destination.write(source, offset, length)
                }
                assertEquals(SOURCE_POSITION, source.position(), "$name: source position unchanged")
                assertEquals(SOURCE_LIMIT, source.limit(), "$name: source limit unchanged")
                assertEquals(1, destination.position(), "$name: destination position unchanged")
            }
        }

    @Test
    fun aRangeLargerThanTheDestinationThrowsOverflowAndChangesNothing() =
        forEachPair { name, source, destination ->
            destination.position(destination.limit() - 4)
            assertFailsWith<BufferOverflowException>("$name: 5 bytes into 4") { destination.write(source, 0, 5) }
            assertEquals(SOURCE_POSITION, source.position(), "$name: source position unchanged")
            assertEquals(destination.limit() - 4, destination.position(), "$name: destination position unchanged")
        }

    private companion object {
        const val SOURCE_SIZE = 64
        const val SOURCE_POSITION = 13
        const val SOURCE_LIMIT = 50
        const val SLICE_START = 4
    }
}
