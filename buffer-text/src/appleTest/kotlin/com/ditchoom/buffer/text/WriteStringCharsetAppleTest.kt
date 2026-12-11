package com.ditchoom.buffer.text

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import kotlin.test.Test
import kotlin.test.assertFailsWith

class WriteStringCharsetAppleTest {
    private fun allocateNativeAppleBuffer(size: Int) = BufferFactory.Default.allocate(size.bytes)

    @Test
    fun unrepresentableTextInNonUtf8CharsetThrowsInsteadOfCrashing() {
        val buffer = allocateNativeAppleBuffer(16)
        assertFailsWith<IllegalArgumentException> {
            buffer.writeString("€", Charset.ASCII)
        }
    }
}
