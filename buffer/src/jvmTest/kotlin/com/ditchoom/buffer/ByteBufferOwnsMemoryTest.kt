package com.ditchoom.buffer

import java.lang.management.BufferPoolMXBean
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A ByteBuffer taken out of a buffer keeps the buffer's memory alive, whichever way it was taken and even when nothing else of
 * the buffer is kept.
 *
 * The JVM counts the native memory its buffers hold. Each case keeps only a ByteBuffer of a few large buffers, waits until the
 * collector has given back everything else, and then the kept memory must still be counted and hold what was written.
 */
class ByteBufferOwnsMemoryTest {
    @Test
    fun byteBuffer() = keepsMemoryAlive { it.jvm() }

    @Test
    fun duplicate() = keepsMemoryAlive { it.jvm().duplicate() }

    @Test
    fun sliceOfTheByteBuffer() = keepsMemoryAlive { it.jvm().slice() }

    @Test
    fun readOnlyView() = keepsMemoryAlive { it.jvm().asReadOnlyBuffer() }

    @Test
    fun nativeData() = keepsMemoryAlive { it.toNativeData().byteBuffer }

    @Test
    fun mutableNativeData() = keepsMemoryAlive { it.toMutableNativeData().byteBuffer }

    @Test
    fun byteBufferOfASlice() = keepsMemoryAlive { it.slice().jvm() }

    @Test
    fun byteBufferOfASliceOfASlice() = keepsMemoryAlive { it.slice().slice().jvm() }

    @Test
    fun nativeDataOfASlice() = keepsMemoryAlive { it.slice().toNativeData().byteBuffer }

    @Test
    fun byteBufferOfASharedBuffer() = keepsMemoryAlive(BufferFactory.shared()) { it.jvm() }

    private fun PlatformBuffer.jvm(): ByteBuffer = (unwrapFully() as BaseJvmBuffer).byteBuffer

    private fun keepsMemoryAlive(
        factory: BufferFactory = BufferFactory.Default,
        take: (PlatformBuffer) -> ByteBuffer,
    ) {
        val kept = List(BUFFERS) { take(filled(factory)) }
        // Twice: memory that was unreachable in the first round has been given back by the end of the second.
        repeat(2) { untilOnlyTheKeptMemoryIsCounted() }
        val counted = direct.memoryUsed
        assertTrue(counted >= KEPT_BYTES, "memory was given back while a ByteBuffer of it is held: $counted of $KEPT_BYTES bytes are left")
        for (view in kept) {
            assertEquals(BUFFER_BYTES, view.remaining())
            for (at in 0 until BUFFER_BYTES step 4096) assertEquals(MARK, view.get(at))
        }
    }

    private fun filled(factory: BufferFactory): PlatformBuffer {
        val buffer = factory.allocate(BUFFER_BYTES.bytes)
        repeat(BUFFER_BYTES) { buffer.writeByte(MARK) }
        buffer.resetForRead()
        return buffer
    }

    /**
     * Drops twice as much as is kept, so what is left of the dropped memory alone holds the loop, and lets the collector run until
     * no more than the kept memory is counted.
     */
    private fun untilOnlyTheKeptMemoryIsCounted() {
        repeat(2 * BUFFERS) { BufferFactory.Default.allocate(BUFFER_BYTES.bytes) }
        do {
            System.gc()
            Thread.yield()
        } while (direct.memoryUsed >= KEPT_BYTES + BUFFER_BYTES)
    }

    private companion object {
        const val BUFFERS = 4
        const val BUFFER_BYTES = 16 * 1024 * 1024
        const val KEPT_BYTES = BUFFERS * BUFFER_BYTES
        const val MARK: Byte = 0x5A
        val direct: BufferPoolMXBean =
            ManagementFactory.getPlatformMXBeans(BufferPoolMXBean::class.java).first { it.name == "direct" }
    }
}
