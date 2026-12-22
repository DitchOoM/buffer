package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.crypto.CryptoTestVectors.ascii
import com.ditchoom.buffer.crypto.CryptoTestVectors.hexBuffer
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

/** The result buffer of a seal or a derivation goes back to its factory when the call ends without a result. */
class ResultBufferGivenBackTest {
    private val keyHex = "feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308"
    private val nonceHex = "cafebabefacedbaddecaf888"

    @Test
    fun sealWithAClosedKeyGivesTheResultBufferBack() =
        runTest {
            val key = AesGcmKey.of(hexBuffer(keyHex))
            (key as AutoCloseable).close()
            val ops = aesGcmAsyncOps()
            val f = CountingFactory()
            assertFails { ops.seal(key, ascii("hello"), Aad.None, f) }
            assertFails { ops.sealWithNonce(key, hexBuffer(nonceHex), ascii("hello"), Aad.None, f) }
            assertEquals(0, f.live, "a closed key left ${f.live} of ${f.allocations} buffers unreleased")
        }

    @Test
    fun blockingSealWithAClosedKeyGivesTheResultBufferBack() {
        val ops = (CryptoCapabilities.aesGcm as? Aead.Blocking)?.ops ?: return
        val key = AesGcmKey.of(hexBuffer(keyHex))
        (key as AutoCloseable).close()
        val f = CountingFactory()
        assertFails { ops.sealBlocking(key, ascii("hello"), Aad.None, f) }
        assertFails { ops.sealWithNonceBlocking(key, hexBuffer(nonceHex), ascii("hello"), Aad.None, f) }
        assertEquals(0, f.live, "a closed key left ${f.live} of ${f.allocations} buffers unreleased")
    }

    @Test
    fun aDerivationLongerThanTheKdfAllowsGivesTheResultBufferBack() {
        val f = CountingFactory()
        assertFails { Hkdf.derive(Salt.None, hexBuffer(keyHex), Info.None, 255 * 32 + 1, f) }
        assertEquals(0, f.live, "an oversized derive left ${f.live} of ${f.allocations} buffers unreleased")
        assertEquals(0, CountingFactory().live)
        // the factory is still usable
        assertEquals(16, Hkdf.derive(Salt.None, hexBuffer(keyHex), Info.None, 16, BufferFactory.Default).remaining())
    }
}
