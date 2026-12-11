package com.ditchoom.buffer.text

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals

class ReadStringCharsetJvmTest {
    @Test
    fun `non-UTF8 charset falls back to the decoder path`() {
        val bytes = byteArrayOf(0xE9.toByte(), 0x20) // 0xE9 = U+00E9 in Latin-1
        val buffer = BufferFactory.Default.allocate(bytes.size.bytes)
        buffer.writeBytes(bytes)
        buffer.resetForRead()
        assertEquals("é ", buffer.readString(bytes.size, Charset.ISOLatin1))
    }
}
