package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/**
 * The reference count and the freed flag of a pooled handle share one word. These pin what each of them does on its own
 * and that neither disturbs the other, in both threading modes (the word is a plain field in one and an atomic in the other).
 */
class PooledBufferStateTests {
    private val modes = listOf(ThreadingMode.SingleThreaded, ThreadingMode.MultiThreaded)

    private fun pool(mode: ThreadingMode) = BufferPool(mode, maxPoolSize = 4, defaultBufferSize = 64.bytes)

    private fun ReadBuffer.free() = (this as PlatformBuffer).freeNativeMemory()

    @Test
    fun aSecondFreeReturnsTheChunkOnce() {
        for (mode in modes) {
            val pool = pool(mode)
            val buffer = pool.acquire(64.bytes)
            buffer.free()
            buffer.free()
            // A chunk handed back twice would be handed out twice.
            val a = pool.acquire(64.bytes)
            val b = pool.acquire(64.bytes)
            a.writeByte(1)
            b.writeByte(2)
            a.resetForRead()
            assertEquals(1, a.readByte(), "$mode: two acquirers share one chunk")
            pool.trim()
        }
    }

    @Test
    fun aFreedHandleRefusesUseAndASliceOutlivesIt() {
        for (mode in modes) {
            val pool = pool(mode)
            val buffer = pool.acquire(64.bytes)
            buffer.writeByte(7)
            buffer.resetForRead()
            val slice = buffer.slice()
            buffer.free()
            assertFailsWith<IllegalStateException>("$mode: a freed handle is read") { buffer.readByte() }
            assertFailsWith<IllegalStateException>("$mode: a freed handle is sliced") { buffer.slice() }
            // The slice holds the chunk: it is still readable, and the pool has not handed the chunk to anyone else.
            val other = pool.acquire(64.bytes)
            other.writeByte(99)
            assertEquals(7, slice.readByte(), "$mode: the chunk went back while a slice held it")
            other.free()
            slice.free()
            pool.trim()
        }
    }

    @Test
    fun aSliceReleasedTwiceDropsOneReference() {
        for (mode in modes) {
            val pool = pool(mode)
            val buffer = pool.acquire(64.bytes)
            val slice = buffer.slice()
            slice.free()
            slice.free()
            // The handle's own reference is still held: it is usable, and freeing it returns the chunk exactly once.
            buffer.writeByte(3)
            buffer.free()
            val a = pool.acquire(64.bytes)
            val b = pool.acquire(64.bytes)
            a.writeByte(1)
            b.writeByte(2)
            a.resetForRead()
            assertEquals(1, a.readByte(), "$mode: a double release of a slice returned the chunk early or twice")
            pool.trim()
        }
    }

    @Test
    fun manyReferencesDoNotReachTheFreedFlag() {
        for (mode in modes) {
            val pool = pool(mode)
            val buffer = pool.acquire(64.bytes)
            val slices = List(50_000) { buffer.slice() }
            buffer.writeByte(5) // a count that large has not set the freed flag
            buffer.free()
            assertFailsWith<IllegalStateException> { buffer.readByte() }
            slices.forEach { it.free() }
            val again = pool.acquire(64.bytes)
            again.writeByte(1)
            assertNotEquals(0, again.capacity)
            again.free()
            pool.trim()
        }
    }
}
