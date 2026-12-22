package com.ditchoom.buffer

import java.lang.management.BufferPoolMXBean
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.test.fail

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

    /** The cases above test the JDK 21+ classes only where these are the ones that run: in `jvmFfmTest`. */
    @Test
    fun theFfmLaneRunsTheFfmBuffers() {
        if (System.getProperty("buffer.test.lane") == "ffm") assertIs<FfmAutoBuffer>(BufferFactory.Default.allocate(1.bytes))
    }

    private fun PlatformBuffer.jvm(): ByteBuffer = (unwrapFully() as BaseJvmBuffer).byteBuffer

    private fun keepsMemoryAlive(
        factory: BufferFactory = BufferFactory.Default,
        take: (PlatformBuffer) -> ByteBuffer,
    ) {
        // Twice: what was unreachable in the first round has been given back by the end of the second.
        repeat(2) { collectDroppedAbove(direct.memoryUsed) }
        val before = direct.memoryUsed
        val kept = List(BUFFERS) { take(filled(factory)) }
        repeat(2) { collectDroppedAbove(before + KEPT_BYTES) }
        val held = direct.memoryUsed - before
        // One buffer less than all: memory that other tests left behind may still be given back meanwhile.
        assertTrue(
            held > KEPT_BYTES - BUFFER_BYTES,
            "memory was given back while a ByteBuffer of it is held: $held of $KEPT_BYTES bytes are left",
        )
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
     * Drops twice as much as a test keeps, so that a part of it alone is over the bound, and lets the collector run until less than
     * one buffer above [level] is counted.
     */
    private fun collectDroppedAbove(level: Long) {
        repeat(2 * BUFFERS) { BufferFactory.Default.allocate(BUFFER_BYTES.bytes) }
        repeat(MOST_COLLECTIONS) {
            System.gc()
            Thread.yield()
            if (direct.memoryUsed < level + BUFFER_BYTES) return
        }
        fail("$MOST_COLLECTIONS collections did not give the dropped memory back: ${direct.memoryUsed} bytes are left, $level expected")
    }

    private companion object {
        const val BUFFERS = 4
        const val BUFFER_BYTES = 16 * 1024 * 1024
        const val KEPT_BYTES = BUFFERS * BUFFER_BYTES
        const val MOST_COLLECTIONS = 1_000
        const val MARK: Byte = 0x5A
        val direct: BufferPoolMXBean =
            ManagementFactory.getPlatformMXBeans(BufferPoolMXBean::class.java).first { it.name == "direct" }
    }
}
