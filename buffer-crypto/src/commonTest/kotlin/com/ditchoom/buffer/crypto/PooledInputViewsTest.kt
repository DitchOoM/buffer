package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.pool.BufferPool
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An input taken from a pool goes back to that pool once the caller releases it, whatever the call did with
 * it: after the call returns, the pool holds the one chunk again.
 */
class PooledInputViewsTest {
    private fun pooledInput(
        pool: BufferPool,
        length: Int,
    ): ReadBuffer {
        val buffer = pool.allocate(length.bytes)
        repeat(length) { buffer.writeByte((it * 7 + 1).toByte()) }
        buffer.resetForRead()
        return buffer
    }

    private fun check(
        name: String,
        length: Int = 32,
        call: (ReadBuffer) -> Unit,
    ) {
        val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = 256.bytes)
        val input = pooledInput(pool, length)
        call(input)
        input.freeIfNeeded()
        assertEquals(1, pool.stats().currentPoolSize, "$name: the pooled input did not come back to its pool")
    }

    @Test
    fun hashesAndMacsTakeNothingFromAPooledInput() {
        check("sha256") { sha256(it, BufferFactory.Default) }
        check("sha384") { sha384(it, BufferFactory.Default) }
        check("sha512") { sha512(it, BufferFactory.Default) }
        check("hmacSha256 message") { hmacSha256(hexBufferOf(16), it, BufferFactory.Default) }
        check("hmacSha256 key") { hmacSha256(it, hexBufferOf(16), BufferFactory.Default) }
        check("hmacSha384") { hmacSha384(hexBufferOf(16), it, BufferFactory.Default) }
        check("hmacSha512") { hmacSha512(hexBufferOf(16), it, BufferFactory.Default) }
        check("hmacSha1") { hmacSha1(hexBufferOf(16), it, BufferFactory.Default) }
    }

    @Test
    fun keyImportTakesNothingFromAPooledInput() {
        check("AesGcmKey.of") { AesGcmKey.of(it).close() }
        check("KeyAgreementPublicKey.of") { KeyAgreementPublicKey.of(KeyAgreementCurve.X25519, it) }
    }

    @Test
    fun hpkeKeyWrapTakesNothingFromAPooledInput() {
        check("hpkeAeadKeyOf aes128", length = 16) { hpkeAeadKeyOf(HpkeAead.Aes128Gcm, it).closeMaterial() }
        check("hpkeAeadKeyOf aes256", length = 32) { hpkeAeadKeyOf(HpkeAead.Aes256Gcm, it).closeMaterial() }
        check("hpkeAeadKeyOf chacha", length = 32) { hpkeAeadKeyOf(HpkeAead.ChaCha20Poly1305, it).closeMaterial() }
    }

    private fun hexBufferOf(length: Int): ReadBuffer {
        val b = BufferFactory.Default.allocate(length.bytes)
        repeat(length) { b.writeByte(it.toByte()) }
        b.resetForRead()
        return b
    }
}
