package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class BufferWrapperTest {
    private class Counting(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner,
        BufferWrapper {
        var written = 0

        override fun wrapped(): PlatformBuffer = inner

        override fun writeByte(byte: Byte): WriteBuffer {
            written++
            inner.writeByte(byte)
            return this
        }
    }

    private class Opaque(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner

    private class SelfReturning(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner,
        BufferWrapper {
        override fun wrapped(): PlatformBuffer = this
    }

    private class Loop(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner,
        BufferWrapper {
        lateinit var other: Loop

        override fun wrapped(): PlatformBuffer = other
    }

    @Test
    fun aDelegatingWrapperReachesTheBuffersMemory() {
        val inner = BufferFactory.Default.allocate(16.bytes)
        val wrapper = Counting(inner)
        assertSame(inner.unwrapFully(), wrapper.unwrapFully())
        assertEquals(inner.nativeMemoryAccess != null, wrapper.nativeMemoryAccess != null)
        wrapper.writeByte(1)
        assertEquals(1, wrapper.written)
        assertEquals(1, inner.position())
    }

    @Test
    fun aWrapperThatDoesNotImplementItStaysOpaque() {
        val inner = BufferFactory.Default.allocate(16.bytes)
        val opaque = Opaque(inner)
        assertSame(opaque, opaque.unwrapFully())
    }

    @Test
    fun aChainOfWrappersIsFollowedToTheEnd() {
        val inner = BufferFactory.Default.allocate(16.bytes)
        val chain = Counting(Counting(inner))
        assertSame(inner.unwrapFully(), chain.unwrapFully())
        assertEquals(inner.nativeMemoryAccess != null, chain.nativeMemoryAccess != null)
    }

    @Test
    fun aWrapperThatReturnsItselfEndsTheWalkThere() {
        val wrapper = SelfReturning(BufferFactory.Default.allocate(8.bytes))
        assertSame(wrapper, wrapper.unwrapFully())
    }

    @Test
    fun aCycleFailsRatherThanLoopingForEver() {
        val a = Loop(BufferFactory.Default.allocate(8.bytes))
        val b = Loop(BufferFactory.Default.allocate(8.bytes))
        a.other = b
        b.other = a
        assertFailsWith<IllegalStateException> { a.unwrapFully() }
    }
}
