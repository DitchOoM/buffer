package com.ditchoom.buffer

import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals

/** What counts as this library's own memory: what its factories make on this Java, and no class of an application. */
@OptIn(InternalBufferApi::class)
class OwnMemoryTest {
    private class AppsBuffer(
        bytes: ByteBuffer,
    ) : BaseJvmBuffer(bytes) {
        override fun slice(byteOrder: ByteOrder): PlatformBuffer = AppsBuffer(byteBuffer.slice())

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): PlatformBuffer = AppsBuffer(byteBuffer.slice(offset, length))
    }

    @Test
    fun whatTheFactoriesMake() {
        val made =
            mapOf(
                "Default" to BufferFactory.Default,
                "managed" to BufferFactory.managed(),
                "shared" to BufferFactory.shared(),
                "deterministic" to BufferFactory.deterministic(),
            ).mapValues { (_, factory) -> factory.allocate(16.bytes) }
        val own = made.mapValues { (_, buffer) -> buffer.isOwnMemory() to buffer.slice().isOwnMemory() }
        assertEquals(made.mapValues { true to true }, own)
        for (buffer in made.values) buffer.freeNativeMemory()
    }

    @Test
    fun aClassOfAnApplication() {
        assertEquals(false, AppsBuffer(ByteBuffer.allocate(16)).isOwnMemory())
        assertEquals(false, AppsBuffer(ByteBuffer.allocateDirect(16)).slice().isOwnMemory())
    }
}
