package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `set(index, source, sourceOffset, length)` places an absolute range of [source] at an absolute index of the destination
 * and moves nothing: not the destination's position or limit, not the source's. Whatever position a write by index left
 * on the destination, the bytes land at [index]. Run for every factory pair and both byte orders.
 */
class SetSourceRangeTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "shared" to BufferFactory.shared(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun forEachPair(block: (String, ReadBuffer, PlatformBuffer) -> Unit) {
        for ((srcName, srcFactory) in factories) {
            for ((dstName, dstFactory) in factories) {
                for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
                    val source = srcFactory.allocate(SIZE.bytes, order)
                    for (i in 0 until SIZE) source.writeByte(i.toByte())
                    source.position(SOURCE_POSITION)
                    source.setLimit(SOURCE_LIMIT)
                    val destination = dstFactory.allocate(SIZE.bytes, ByteOrder.BIG_ENDIAN)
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

    private fun fill(destination: PlatformBuffer) {
        for (i in 0 until SIZE) destination[i] = SENTINEL
    }

    @Test
    fun theBytesLandAtTheIndexWhateverPositionTheDestinationWasLeftAt() =
        forEachPair { name, source, destination ->
            for (leftAt in listOf(0, INDEX - 3, INDEX, INDEX + LENGTH + 2, SIZE)) {
                fill(destination)
                destination.position(leftAt)
                destination.set(INDEX, source, FROM, LENGTH)
                assertEquals(leftAt, destination.position(), "$name: position left at $leftAt unchanged")
                assertEquals(SIZE, destination.limit(), "$name: limit unchanged")
                assertEquals(SOURCE_POSITION, source.position(), "$name: source position unchanged")
                assertEquals(SOURCE_LIMIT, source.limit(), "$name: source limit unchanged")
                for (i in 0 until SIZE) {
                    val expected = if (i in INDEX until INDEX + LENGTH) (FROM + i - INDEX).toByte() else SENTINEL
                    assertEquals(expected, destination[i], "$name: byte $i, position left at $leftAt")
                }
            }
        }

    @Test
    fun aRangeOutsideEitherBufferWritesNothingAndMovesNothing() =
        forEachPair { name, source, destination ->
            fill(destination)
            destination.position(5)
            assertFailsWith<BufferOverflowException>("$name: past the destination's limit") {
                destination.set(SIZE - LENGTH + 1, source, FROM, LENGTH)
            }
            assertFailsWith<BufferOverflowException>("$name: negative index") { destination.set(-1, source, FROM, LENGTH) }
            assertFailsWith<BufferUnderflowException>("$name: past the source's limit") {
                destination.set(INDEX, source, SOURCE_LIMIT - LENGTH + 1, LENGTH)
            }
            assertEquals(5, destination.position(), "$name: position")
            for (i in 0 until SIZE) assertEquals(SENTINEL, destination[i], "$name: byte $i untouched")
            destination.set(INDEX, source, FROM, 0)
            assertEquals(5, destination.position(), "$name: an empty range")
        }

    private companion object {
        const val SIZE = 128
        const val SOURCE_POSITION = 11
        const val SOURCE_LIMIT = 100
        const val FROM = 9
        const val INDEX = 37
        const val LENGTH = 40
        const val SENTINEL: Byte = 0x55
    }
}
