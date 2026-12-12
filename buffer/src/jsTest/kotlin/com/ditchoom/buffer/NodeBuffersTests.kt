package com.ditchoom.buffer

import org.khronos.webgl.get
import org.khronos.webgl.set
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NodeBuffersTests {
    // The jsTest set also runs in a browser, which has no Node Buffer.
    private val isNode: Boolean = js("typeof Buffer !== 'undefined'") as Boolean

    private fun pooled(text: String): dynamic = js("Buffer.from(text)")

    private fun owning(size: Int): dynamic = js("Buffer.from(new ArrayBuffer(size))")

    private fun slabView(
        offset: Int,
        length: Int,
    ): dynamic =
        js(
            "(function(o, n) { var big = Buffer.alloc(256, 0x55); for (var i = 0; i < n; i++) big[o + i] = i + 1; return big.subarray(o, o + n); })",
        )(offset, length)

    @Test
    fun poolViewIsWrappedAliasingExactlyItsRange() {
        if (!isNode) return
        val node = slabView(40, 10)
        val whole = node.buffer
        assertEquals(40, node.byteOffset as Int)
        val wrapped = PlatformBuffer.wrapNodeBuffer(node) as JsBuffer
        assertEquals(10, wrapped.capacity)
        assertEquals(10, wrapped.remaining())
        assertEquals(40, wrapped.buffer.byteOffset)
        assertTrue(wrapped.buffer.buffer === whole, "must alias the Buffer's ArrayBuffer, not a copy")
        assertEquals((1..10).toList(), (0 until 10).map { wrapped.readByte().toInt() })
    }

    @Test
    fun writesThroughTheWrapperStayInsideTheViewedRange() {
        if (!isNode) return
        val node = slabView(40, 10)
        val wrapped = PlatformBuffer.wrapNodeBuffer(node)
        wrapped.writeByte(0x77)
        wrapped.set(9, 0x66.toByte())
        assertEquals(0x77, (node[0] as Int))
        assertEquals(0x66, (node[9] as Int))
        val all = js("new Uint8Array(node.buffer)")
        for (i in 0 until 256) {
            if (i in 40..49) continue
            assertEquals(0x55, (all[i] as Int), "byte $i outside the view changed")
        }
        node[3] = 99 // the source's own write is visible to the reader
        assertEquals(99.toByte(), wrapped.get(3))
    }

    @Test
    fun smallPooledStringBufferIsReadFromItsOffset() {
        if (!isNode) return
        val node = pooled("hello")
        val wrapped = PlatformBuffer.wrapNodeBuffer(node)
        assertEquals(5, wrapped.remaining())
        assertEquals("hello", wrapped.readString(5))
        node[0] = 'X'.code // zero-copy: the producer's write is visible
        assertEquals('X'.code.toByte(), wrapped.get(0))
    }

    @Test
    fun ownedArrayBufferIsWrappedWithoutCopy() {
        if (!isNode) return
        val node = owning(64)
        val wrapped = PlatformBuffer.wrapNodeBuffer(node) as JsBuffer
        assertEquals(64, wrapped.remaining())
        node[3] = 9
        assertEquals(9.toByte(), wrapped.get(3))
    }

    @Test
    fun uint8ArrayViewDoesNotConsumeAndSharesTheBacking() {
        if (!isNode) return
        val buffer = BufferFactory.Default.allocate(8.bytes)
        repeat(8) { buffer.writeByte(it.toByte()) }
        buffer.resetForRead()
        buffer.readByte()
        val view = buffer.asUint8Array()
        assertEquals(7, view.length)
        assertEquals(1, view[0].toInt())
        assertEquals(1, buffer.position())
        assertEquals(8, buffer.limit())
        view[0] = 77
        assertEquals(77.toByte(), buffer.get(1))
        val sub = buffer.asUint8Array(4, 3)
        assertEquals(listOf(4, 5, 6), (0 until 3).map { sub[it].toInt() })
    }

    private class Decorated(
        private val inner: ReadBuffer,
    ) : ReadBuffer by inner

    @Test
    fun nonJsBufferIsCopiedOnceAndLeavesTheSourceUnmoved() {
        if (!isNode) return
        val inner = BufferFactory.Default.allocate(6.bytes)
        repeat(6) { inner.writeByte((10 + it).toByte()) }
        inner.resetForRead()
        val source = Decorated(inner)
        source.readByte()
        val view = source.asUint8Array()
        assertEquals(5, view.length)
        assertEquals(11, view[0].toInt())
        assertEquals(1, source.position())
        assertEquals(6, source.limit())
        view[0] = 99 // a copy: the source is not written through
        assertEquals(11.toByte(), inner.get(1))
        val sub = source.asUint8Array(2, 3)
        assertEquals(listOf(12, 13, 14), (0 until 3).map { sub[it].toInt() })
        val behind = source.asUint8Array(0, 2) // behind the cursor: absolute reads
        assertEquals(listOf(10, 11), (0 until 2).map { behind[it].toInt() })
        assertEquals(1, source.position())
    }
}
