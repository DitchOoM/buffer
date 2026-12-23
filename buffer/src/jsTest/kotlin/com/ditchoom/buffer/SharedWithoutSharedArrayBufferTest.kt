package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals

/** A browser gives `SharedArrayBuffer` to cross-origin isolated pages alone; elsewhere `shared()` allocates ordinary memory. */
class SharedWithoutSharedArrayBufferTest {
    @Test
    fun sharedAllocatesOrdinaryMemoryWhereThePageHasNoSharedArrayBuffer() {
        val global = js("globalThis")
        val descriptor = js("Object").getOwnPropertyDescriptor(global, "SharedArrayBuffer")
        js("Reflect").deleteProperty(global, "SharedArrayBuffer")
        try {
            val buffer = BufferFactory.shared().allocate(8.bytes)
            buffer.writeLong(0x0102030405060708L)
            buffer.resetForRead()
            assertEquals(0x0102030405060708L, buffer.readLong())
        } finally {
            if (descriptor != null) js("Object").defineProperty(global, "SharedArrayBuffer", descriptor)
        }
    }
}
