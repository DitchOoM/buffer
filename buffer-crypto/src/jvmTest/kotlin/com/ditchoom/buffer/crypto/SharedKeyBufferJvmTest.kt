package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * The JVM key-byte paths for a key buffer that is not heap-backed. They went through `toByteArray()`,
 * which advances the buffer's position and puts it back: a second thread using the same key object in
 * that window saw the cursor at the limit (issue #468). The hook runs a second read at the first cursor
 * write; the fix is that nothing writes the cursor, so the count stays zero.
 */
class SharedKeyBufferJvmTest {
    private val bytes = ByteArray(48) { (it * 3 + 7).toByte() }

    private class CursorWrites : CopyHooks() {
        var count = 0
        var onFirst: (() -> Unit)? = null

        private fun hit() {
            count++
            val once = onFirst ?: return
            onFirst = null
            once()
        }

        override fun beforeSetPosition(buffer: PlatformBuffer) = hit()

        override fun beforeSetLimit(buffer: PlatformBuffer) = hit()
    }

    private fun hooked(hooks: CopyHooks): HookedBuffer =
        BufferFactory.Default.allocate(bytes.size.bytes).let {
            it.writeBytes(bytes, 0, bytes.size)
            it.resetForRead()
            HookedBuffer(it, hooks)
        }

    @Test
    fun keyBytesDoesNotWriteTheKeyCursor() {
        val hooks = CursorWrites()
        val key = hooked(hooks)
        var nested: ByteArray? = null
        hooks.onFirst = { nested = key.keyBytes() }
        assertContentEquals(bytes, key.keyBytes())
        assertEquals(0, hooks.count, "keyBytes wrote the key buffer's position or limit")
        nested?.let { assertContentEquals(bytes, it, "a read that arrived mid-copy") }
        assertContentEquals(bytes, key.keyBytes(), "a later read")
    }

    @Test
    fun hmacKeyIsNotWrittenWhileTheMacIsKeyed() {
        val hooks = CursorWrites()
        val key = hooked(hooks)
        HmacSha256Mac(key).close()
        HmacSha1Mac(key).close()
        HmacSha384Mac(key).close()
        HmacSha512Mac(key).close()
        assertEquals(0, hooks.count, "keying an HMAC wrote the key buffer's position or limit")
        assertEquals(bytes.size, key.remaining(), "the key buffer must still have all of its bytes remaining")
    }
}
