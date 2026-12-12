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

    @Test
    fun pooledViewIsIsolatedFromThePool() {
        if (!isNode) return
        val node = pooled("hello")
        assertTrue((node.buffer.byteLength as Int) > 5, "Buffer.from of a short string must be a pool slice")
        val wrapped = PlatformBuffer.wrapNodeBuffer(node)
        assertEquals(5, wrapped.remaining())
        node[0] = 'X'.code // the pool's other tenant writes its own bytes
        assertEquals('h'.code.toByte(), wrapped.readByte())
    }

    @Test
    fun heldPooledBuffersSurviveLaterPoolTraffic() {
        if (!isNode) return
        val held = (0 until 200).map { PlatformBuffer.wrapNodeBuffer(pooled("msg-$it")) to "msg-$it" }
        repeat(200) {
            val other = pooled("zzzzzzzz")
            other.fill(0x7f)
        }
        for ((buffer, text) in held) assertEquals(text, buffer.readString(buffer.remaining()))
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
