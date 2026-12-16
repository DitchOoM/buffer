package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.toByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * Issue #468's class of bug beyond the key storage: a long-lived key object hands one stored buffer
 * to every caller, so a read that writes that buffer's cursor, even transiently, can be seen by a
 * second thread. Each test wraps the key's own buffer in a [HookedBuffer], and the first time anything
 * writes its position or limit it runs a second read of the same key at that very step (the other
 * thread arriving mid-copy). On the old code the second read saw nothing remaining; now no read writes
 * the cursor, so the hook never fires and the counts stay zero.
 */
class SharedKeyBufferTest {
    private val bytes = ByteArray(65) { (it * 5 + 1).toByte() }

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

    private fun ReadBuffer.contents(): ByteArray = slice().toByteArray()

    private fun check(
        read: () -> ReadBuffer,
        hooks: CursorWrites,
        what: String,
    ) {
        var nested: ByteArray? = null
        hooks.onFirst = { nested = read().contents() }
        val outer = read().contents()
        assertContentEquals(bytes, outer, "$what: the read")
        assertEquals(0, hooks.count, "$what: a read wrote the stored buffer's position or limit ${hooks.count} time(s)")
        nested?.let { assertContentEquals(bytes, it, "$what: a read that arrived mid-copy") }
        assertContentEquals(bytes, read().contents(), "$what: a later read")
    }

    @Test
    fun copyIntoNeverWritesTheSourceCursor() {
        val hooks = CursorWrites()
        val source = hooked(hooks)
        check({
            BufferFactory.Default.allocate(bytes.size.bytes).also {
                copyInto(source, it)
                it.resetForRead()
            }
        }, hooks, "copyInto")
    }

    @Test
    fun verifyKeyExportDoesNotWriteTheKeyBuffer() {
        val hooks = CursorWrites()
        val key = InMemoryVerifyKey(SignatureScheme.Ed25519, hooked(hooks))
        check({ key.exportEncoded(BufferFactory.Default) }, hooks, "VerifyKey.exportEncoded")
    }

    @Test
    fun keyAgreementPrivateKeyExportDoesNotWriteTheKeyBuffer() {
        val hooks = CursorWrites()
        val key = InMemoryKeyAgreementPrivateKey(KeyAgreementCurve.P521, hooked(hooks))
        check({ key.exportEncoded(BufferFactory.Default) }, hooks, "KeyAgreementPrivateKey.exportEncoded")
    }
}
