package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.NegativeByteCountException
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SecureBufferTest {
    // A managed (heap) delegate is used so the buffer stays readable AFTER freeNativeMemory()
    // (managed free is a GC no-op), letting the test observe the wipe in isolation.
    private val secureManaged = BufferFactory.managed().secure()

    @Test
    fun factoryProducesSecureBuffer() {
        assertTrue(secureManaged.allocate(16.bytes) is SecureBuffer)
    }

    @Test
    fun freeWipesEveryByte() {
        val buf = secureManaged.allocate(16.bytes)
        repeat(16) { buf.writeByte(0xFF.toByte()) }
        buf.freeNativeMemory()
        for (i in 0 until 16) assertEquals(0, buf.get(i).toInt(), "byte $i not wiped")
    }

    @Test
    fun freeWipesFullCapacityNotJustRemaining() {
        // Leave position mid-buffer: fill() only covers position..limit, so the wipe must
        // first widen the window to 0..capacity. If it didn't, bytes 0..7 would survive.
        val buf = secureManaged.allocate(16.bytes)
        repeat(16) { buf.writeByte(0xFF.toByte()) }
        buf.position(8)
        buf.freeNativeMemory()
        for (i in 0 until 16) assertEquals(0, buf.get(i).toInt(), "byte $i not wiped")
    }

    @Test
    fun doubleFreeIsIdempotent() {
        val buf = secureManaged.allocate(8.bytes)
        repeat(8) { buf.writeByte(0x7F) }
        buf.freeNativeMemory()
        buf.freeNativeMemory()
        for (i in 0 until 8) assertEquals(0, buf.get(i).toInt())
    }

    // --- DoS cap: maxAllocationBytes ---

    @Test
    fun allocateWithinCapSucceeds() {
        val secure = BufferFactory.managed().secure(maxAllocationBytes = 64.bytes)
        assertTrue(secure.allocate(64.bytes) is SecureBuffer)
        assertTrue(secure.allocate(0.bytes) is SecureBuffer)
    }

    @Test
    fun allocateAboveCapThrows() {
        val secure = BufferFactory.managed().secure(maxAllocationBytes = 64.bytes)
        assertFailsWith<IllegalArgumentException> { secure.allocate(65.bytes) }
    }

    @Test
    fun wrapAboveCapThrows() {
        val secure = BufferFactory.managed().secure(maxAllocationBytes = 4.bytes)
        assertFailsWith<IllegalArgumentException> { secure.wrap(ByteArray(5)) }
        // At the boundary it still succeeds.
        assertTrue(secure.wrap(ByteArray(4)) is SecureBuffer)
    }

    @Test
    fun nonPositiveCapIsRejected() {
        assertFailsWith<IllegalArgumentException> { BufferFactory.managed().secure(maxAllocationBytes = 0.bytes) }
        // A negative count is not constructible at all: the builder rejects it before `secure` is reached.
        assertFailsWith<NegativeByteCountException> { (-1).bytes }
    }

    @Test
    fun defaultCapIsFiniteBackstop() {
        val secure = BufferFactory.managed().secure() // default == DEFAULT_MAX_SECURE_ALLOCATION_BYTES
        // A request above the default backstop is rejected before any allocation (no 16 MiB alloc).
        assertFailsWith<IllegalArgumentException> {
            secure.allocate(DEFAULT_MAX_SECURE_ALLOCATION_BYTES + 1.bytes)
        }
        // A normal key-material-sized allocation still succeeds.
        assertTrue(secure.allocate(64.bytes) is SecureBuffer)
    }
}
