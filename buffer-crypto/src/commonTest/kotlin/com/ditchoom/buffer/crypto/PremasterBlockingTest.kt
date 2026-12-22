package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.crypto.CryptoTestVectors.toHex
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The blocking raw premaster agrees with the suspend one, with itself from both sides, and validates the peer. */
class PremasterBlockingTest {
    private val curves = listOf(KeyAgreementCurve.X25519, KeyAgreementCurve.P256, KeyAgreementCurve.P384, KeyAgreementCurve.P521)

    @Test
    fun blockingPremasterMatchesTheSuspendOneAndBothSidesAgree() =
        runTest {
            for (curve in curves) {
                val ops = (CryptoCapabilities.keyAgreement(curve) as? KeyAgreementSupport.Blocking)?.ops ?: continue
                val a = ops.generateKeyPairBlocking()
                val b = ops.generateKeyPairBlocking()
                val ab = ops.deriveTlsPremasterSecretBlocking(a.privateKey, b.publicKey)
                val ba = ops.deriveTlsPremasterSecretBlocking(b.privateKey, a.publicKey)
                val suspended = ops.deriveTlsPremasterSecret(a.privateKey, b.publicKey)
                assertEquals(ab.toHex(), ba.toHex(), curve.curveName)
                assertEquals(suspended.toHex(), ab.toHex(), curve.curveName)
                assertEquals(curve.sharedSecretBytes.inWholeBytes.toInt(), ab.limit())
                ab.freeNativeMemory()
                ba.freeNativeMemory()
                suspended.freeNativeMemory()
                a.close()
                b.close()
            }
        }

    @Test
    fun aKeyOnAnotherCurveIsRefused() {
        val x = (CryptoCapabilities.keyAgreement(KeyAgreementCurve.X25519) as? KeyAgreementSupport.Blocking)?.ops ?: return
        val p = (CryptoCapabilities.keyAgreement(KeyAgreementCurve.P256) as? KeyAgreementSupport.Blocking)?.ops ?: return
        val mine = p.generateKeyPairBlocking()
        val theirs = p.generateKeyPairBlocking()
        assertFailsWith<IllegalArgumentException> { x.deriveTlsPremasterSecretBlocking(mine.privateKey, theirs.publicKey) }
        mine.close()
        theirs.close()
    }
}
