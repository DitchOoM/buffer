package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

@OptIn(InternalBufferApi::class)
class TextForwardingTest {
    /** Keeps its bytes in [inner]; a byte written through the wrapper itself fails the test. */
    private class Forwarding(
        private val inner: PlatformBuffer,
    ) : WriteBuffer by inner,
        TextForwarding {
        override fun textDestination(text: CharSequence): WriteBuffer = inner

        override fun stringDestination(text: CharSequence): WriteBuffer = inner

        override fun writeByte(byte: Byte): WriteBuffer = error("text was staged through the wrapper")

        override fun writeBytes(
            bytes: ByteArray,
            offset: Int,
            length: Int,
        ): WriteBuffer = error("text was staged through the wrapper")

        override fun write(buffer: ReadBuffer): Unit = error("text was staged through the wrapper")
    }

    /** Two wrappers deep, over every kind of inner buffer. */
    private class Outer(
        private val inner: Forwarding,
    ) : WriteBuffer by inner,
        TextForwarding {
        override fun textDestination(text: CharSequence): WriteBuffer = inner

        override fun stringDestination(text: CharSequence): WriteBuffer = inner
    }

    @Test
    fun textIsEncodedStraightIntoTheBufferBehind() {
        val text = "a é 世 😀"
        val size = text.utf8Size()
        val pool = BufferPool()
        for (inner in listOf(
            BufferFactory.Default.allocate(64.bytes),
            BufferFactory.managed().allocate(64.bytes),
            pool.allocate(64.bytes),
        )) {
            for (wrapper in listOf(Forwarding(inner), Outer(Forwarding(inner)))) {
                inner.resetForWrite()
                assertSame(wrapper, wrapper.writeString(text))
                assertSame(wrapper, wrapper.writeText(text, Utf8.Strict))
                assertEquals(TextOutcome.Bytes(size), wrapper.writeText(text, Utf8.Checked))
                assertEquals(3 * size, inner.position())
                inner.resetForRead()
                repeat(3) { assertEquals(text, inner.readString(size)) }
            }
            inner.freeNativeMemory()
        }
    }
}
