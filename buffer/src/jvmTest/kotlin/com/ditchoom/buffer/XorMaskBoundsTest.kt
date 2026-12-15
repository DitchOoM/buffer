package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The direct-address path of `xorMask` / `xorMaskCopy` never touches memory outside the buffer or
 * after it was freed: a copy that does not fit throws before writing.
 */
class XorMaskBoundsTest {
    @Test
    fun xorMaskCopyThatDoesNotFitThrowsBeforeWriting() {
        for (factory in listOf(BufferFactory.Default, BufferFactory.managed())) {
            val source = factory.allocate(64.bytes)
            for (i in 0 until 64) source.writeByte(i.toByte())
            source.resetForRead()
            val destination = factory.allocate(64.bytes)
            destination.position(8) // 56 bytes left for 64
            assertFailsWith<BufferOverflowException> { destination.xorMaskCopy(source, 0x11223344) }
            assertEquals(0, source.position(), "source untouched")
            assertEquals(8, destination.position(), "destination untouched")
            for (i in 0 until 64) assertEquals(0.toByte(), destination[i], "byte $i not written")
        }
    }

    @Test
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    fun freedDeterministicBufferNeverReachesFreedMemory() {
        val source = BufferFactory.deterministic().allocate(64.bytes)
        val destination = BufferFactory.deterministic().allocate(64.bytes)
        for (i in 0 until 64) source.writeByte(i.toByte())
        source.resetForRead()
        destination.xorMaskCopy(source, 0x11223344) // resolves both addresses
        destination.resetForRead()
        destination.xorMask(0x11223344)
        source.freeNativeMemory()
        destination.freeNativeMemory()
        // A freed buffer either throws or has nothing left to touch; reaching freed memory through the
        // cached address would crash the JVM here instead.
        val _ = runCatching { destination.xorMask(0x11223344) }
        val _ = runCatching { destination.xorMaskCopy(source, 0x11223344) }
    }
}
