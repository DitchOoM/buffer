package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** `allocatesNativeMemory` is the capability a probe allocation would have reported: no factory says more or less. */
class AllocatesNativeMemoryTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "shared" to BufferFactory.shared(),
            "deterministic" to BufferFactory.deterministic(),
            "sizeLimited managed" to BufferFactory.managed().withSizeLimit(1.KiB),
            "sizeLimited default" to BufferFactory.Default.withSizeLimit(1.KiB),
        )

    @Test
    fun matchesWhatTheAllocatedBufferExposes() {
        for ((name, factory) in factories) {
            val probe = factory.allocate(1.bytes)
            try {
                assertEquals(probe.nativeMemoryAccess != null, factory.allocatesNativeMemory, "$name")
            } finally {
                probe.freeNativeMemory()
            }
        }
    }

    @Test
    fun theManagedFactoryNeverAllocatesNativeMemory() {
        assertFalse(BufferFactory.managed().allocatesNativeMemory)
    }

    @Test
    fun aFactoryThatSaysNothingIsNotClaimedToBeNative() {
        val plain =
            object : BufferFactory {
                override fun allocate(
                    size: ByteCount,
                    byteOrder: ByteOrder,
                ): PlatformBuffer = BufferFactory.Default.allocate(size, byteOrder)

                override fun wrap(
                    array: ByteArray,
                    byteOrder: ByteOrder,
                ): PlatformBuffer = BufferFactory.Default.wrap(array, byteOrder)
            }
        assertFalse(plain.allocatesNativeMemory)
    }
}
