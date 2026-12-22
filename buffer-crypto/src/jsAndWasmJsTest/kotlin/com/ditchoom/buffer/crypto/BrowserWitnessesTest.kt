package com.ditchoom.buffer.crypto

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertIs

/**
 * What a real browser engine resolves: no node:crypto, so the blocking tier is absent and every primitive that
 * has a WebCrypto form is async-only. The build runs this class only in the browser test tasks
 * (jsBrowserTest, wasmJsBrowserTest); the Node tasks run [NodeCryptoBlockingTest] instead.
 */
class BrowserWitnessesTest {
    @Test
    fun aBrowserHasNoNodeCrypto() {
        assertFalse(nodeCryptoAvailable(), "this class runs in a browser")
    }

    @Test
    fun aBrowserResolvesOnlyTheAsyncWitnesses() {
        assertIs<Aead.AsyncOnly<AesGcmKey, SyncCapableAesGcmKey>>(CryptoCapabilities.aesGcm)
        assertIs<AesEcb.Unavailable>(CryptoCapabilities.aesEcb)
        assertIs<OptionalAead.Unavailable>(CryptoCapabilities.chaChaPoly)
        for (scheme in listOf(SignatureScheme.EcdsaP256, SignatureScheme.EcdsaP384, SignatureScheme.EcdsaP521, SignatureScheme.Ed25519)) {
            assertIs<SignatureSupport.AsyncOnly>(CryptoCapabilities.signatures(scheme), scheme.schemeName)
        }
        for (curve in listOf(KeyAgreementCurve.X25519, KeyAgreementCurve.P256, KeyAgreementCurve.P384, KeyAgreementCurve.P521)) {
            assertIs<KeyAgreementSupport.AsyncOnly>(CryptoCapabilities.keyAgreement(curve), curve.curveName)
        }
    }
}
