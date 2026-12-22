package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.crypto.CryptoTestVectors.hexBuffer
import com.ditchoom.buffer.crypto.CryptoTestVectors.toHex
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The Node blocking tier on js and wasmJs: the witnesses a Node engine resolves, the browser-like
 * fallback, and cross-checks of every blocking primitive against the WebCrypto (async) one.
 * The known-answer, RFC 7748, RFC 5869 and Wycheproof suites in commonTest run through the same
 * Blocking witnesses here, so they are not repeated.
 */
class NodeCryptoBlockingTest {
    private val factory = BufferFactory.Default

    private fun gcmKey(): SyncCapableAesGcmKey = AesGcmKey.of(hexBuffer("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"))

    @Test
    fun nodeResolvesBlockingWitnessesForEveryPrimitiveItOffers() {
        assertTrue(nodeCryptoAvailable(), "these tests run under Node")
        assertIs<Aead.Blocking<AesGcmKey, SyncCapableAesGcmKey>>(CryptoCapabilities.aesGcm)
        assertIs<AesEcb.Blocking>(CryptoCapabilities.aesEcb)
        for (scheme in listOf(SignatureScheme.EcdsaP256, SignatureScheme.EcdsaP384, SignatureScheme.EcdsaP521, SignatureScheme.Ed25519)) {
            assertIs<SignatureSupport.Blocking>(CryptoCapabilities.signatures(scheme), scheme.schemeName)
        }
        for (curve in listOf(KeyAgreementCurve.X25519, KeyAgreementCurve.P256, KeyAgreementCurve.P384, KeyAgreementCurve.P521)) {
            assertIs<KeyAgreementSupport.Blocking>(CryptoCapabilities.keyAgreement(curve), curve.curveName)
        }
        // ChaCha20-Poly1305 has no node:crypto counterpart wired here and stays unavailable.
        assertIs<OptionalAead.Unavailable>(CryptoCapabilities.chaChaPoly)
    }

    @Test
    fun aBrowserLikeEngineStaysAsyncOnly() {
        withoutNodeProcess {
            assertFalse(nodeCryptoAvailable())
            assertIs<Aead.AsyncOnly<AesGcmKey, SyncCapableAesGcmKey>>(CryptoCapabilities.aesGcm)
            assertIs<AesEcb.Unavailable>(CryptoCapabilities.aesEcb)
            assertIs<SignatureSupport.AsyncOnly>(CryptoCapabilities.signatures(SignatureScheme.EcdsaP256))
            assertIs<SignatureSupport.AsyncOnly>(CryptoCapabilities.signatures(SignatureScheme.Ed25519))
            assertIs<KeyAgreementSupport.AsyncOnly>(CryptoCapabilities.keyAgreement(KeyAgreementCurve.P256))
            assertIs<KeyAgreementSupport.AsyncOnly>(CryptoCapabilities.keyAgreement(KeyAgreementCurve.X25519))
        }
        // and the Node witnesses are back once process is.
        assertIs<Aead.Blocking<AesGcmKey, SyncCapableAesGcmKey>>(CryptoCapabilities.aesGcm)
    }

    // --- AES-GCM -------------------------------------------------------------------------------

    @Test
    fun gcmBlockingMatchesWebCryptoBothWaysAndRejectsAWrongTag() =
        runTest {
            val key = gcmKey()
            val nonce = hexBuffer("cafebabefacedbaddecaf888")
            val aad = hexBuffer("feedfacedeadbeeffeedfacedeadbeefabaddad2")
            val plaintext =
                hexBuffer(
                    "d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39",
                )
            val blocking = (CryptoCapabilities.aesGcm as Aead.Blocking).ops

            val sealedBlocking = blocking.sealWithNonceBlocking(key, nonce, plaintext, Aad.Of(aad), factory)
            val sealedWebCrypto = aesGcmSealWithNonceAsync(key, nonce, aad, plaintext, factory)
            assertEquals(sealedWebCrypto.toHex(), sealedBlocking.toHex(), "node and WebCrypto seal the same bytes")

            // WebCrypto-sealed opens on node, node-sealed opens in WebCrypto.
            assertEquals(plaintext.toHex(), blocking.openWithNonceBlocking(nonce, sealedWebCrypto, key, Aad.Of(aad), factory).toHex())
            assertEquals(plaintext.toHex(), aesGcmOpenWithNonceAsync(key, nonce, aad, sealedBlocking, factory).toHex())

            // One flipped tag bit: the typed failure, and the destination is left exactly as it was.
            val tampered = copyOf(sealedBlocking)
            tampered.set(tampered.limit() - 1, (tampered.get(tampered.limit() - 1).toInt() xor 1).toByte())
            val dest = factory.allocate(plaintext.remaining().bytes)
            assertFailsWith<VerificationFailed> { aesGcmOpen(key, nonce, aad, tampered, dest) }
            assertEquals(0, dest.position(), "no byte was written")
            assertEquals("00".repeat(plaintext.remaining()), dest.toHex(), "no plaintext was released")
            key.close()
        }

    @Test
    fun gcmAes128UsesTheShortKeyAndSealsNothingWithAnEmptyMessage() {
        val key = AesGcmKey.of(hexBuffer("00000000000000000000000000000000"))
        val nonce = hexBuffer("000000000000000000000000")
        val ops = (CryptoCapabilities.aesGcm as Aead.Blocking).ops
        // NIST GCM test case 1: AES-128, empty plaintext, empty AAD.
        val sealed = ops.sealWithNonceBlocking(key, nonce, hexBuffer(""), Aad.None, factory)
        assertEquals("58e2fccefa7e3061367f1d57a4e7455a", sealed.toHex())
        // NIST GCM test case 2: one zero block.
        val sealed2 = ops.sealWithNonceBlocking(key, nonce, hexBuffer("00000000000000000000000000000000"), Aad.None, factory)
        assertEquals("0388dace60b6a392f328c2b971b2fe78ab6e47d42cec13bdf53a67b21257bddf", sealed2.toHex())
        key.close()
    }

    // --- Signatures ----------------------------------------------------------------------------

    @Test
    fun ed25519BlockingEqualsWebCryptoAndRfc8032Vector() =
        runTest {
            val ops = (CryptoCapabilities.signatures(SignatureScheme.Ed25519) as SignatureSupport.Blocking).ops
            // RFC 8032 section 7.1 test 1 (empty message).
            val seed = hexBuffer("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
            val pub = hexBuffer("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
            val key = SigningKey.ed25519(seed, VerifyKey.ed25519(pub))
            val signature = ops.signBlocking(key, hexBuffer(""), factory)
            assertEquals(
                "e5564300c360ac729086e2cc806e828a84877f1eb8e5d974d873e065224901555fb8821590a33bacc61e39701cf9b46bd25bf5f0595bbe24655141438e7a100b",
                signature.toHex(),
            )
            assertTrue(ops.verifyBlocking(VerifyKey.ed25519(pub), hexBuffer(""), signature))
            if (ed25519AsyncAvailable()) {
                assertTrue(SignatureAsyncOpsImpl(SignatureScheme.Ed25519).verify(VerifyKey.ed25519(pub), hexBuffer(""), signature))
            }
            key.close()
        }

    @Test
    fun ecdsaP256SignedByNodeVerifiesInWebCryptoAndTheOtherWayRound() =
        runTest {
            val ops = (CryptoCapabilities.signatures(SignatureScheme.EcdsaP256) as SignatureSupport.Blocking).ops
            val async = SignatureAsyncOpsImpl(SignatureScheme.EcdsaP256)
            val message = hexBuffer("68656c6c6f2064746c73")
            val nodeKey = ops.generateSigningKeyBlocking()
            val webKey = async.generateSigningKey()
            val byNode = ops.signBlocking(nodeKey, message, factory)
            val byWeb = async.sign(webKey, message, factory)
            assertEquals(64, byNode.remaining(), "P1363 r||s")
            assertTrue(async.verify(nodeKey.verifyKey, message, byNode), "WebCrypto accepts the node signature")
            assertTrue(ops.verifyBlocking(webKey.verifyKey, message, byWeb), "node accepts the WebCrypto signature")
            // A flipped message bit and a signature from another key are refused.
            assertFalse(ops.verifyBlocking(nodeKey.verifyKey, hexBuffer("68656c6c6f2064746c74"), byNode))
            assertFalse(ops.verifyBlocking(webKey.verifyKey, message, byNode))
            // A malformed signature is a failed verification, not an exception.
            assertFalse(ops.verifyBlocking(nodeKey.verifyKey, message, hexBuffer("0102")))
            nodeKey.close()
            webKey.close()
        }

    // --- Key agreement -------------------------------------------------------------------------

    @Test
    fun rfc7748X25519AndCrossChecksAgainstWebCrypto() =
        runTest {
            val ops = (CryptoCapabilities.keyAgreement(KeyAgreementCurve.X25519) as KeyAgreementSupport.Blocking).ops
            // RFC 7748 section 6.1: Alice's private key, Bob's public key, the shared secret.
            val alice =
                importPrivateKey(KeyAgreementCurve.X25519, hexBuffer("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"))
            val bobPublic =
                KeyAgreementPublicKey.of(
                    KeyAgreementCurve.X25519,
                    hexBuffer("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f"),
                )
            val shared = ops.deriveTlsPremasterSecret(alice, bobPublic)
            assertEquals("4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742", shared.toHex())
            shared.freeNativeMemory()
            alice.close()

            for (curve in listOf(KeyAgreementCurve.X25519, KeyAgreementCurve.P256)) {
                val blocking = (CryptoCapabilities.keyAgreement(curve) as KeyAgreementSupport.Blocking).ops
                val a = blocking.generateKeyPairBlocking()
                val b = KeyAgreementAsyncOpsImpl(curve).generateKeyPair()
                val info = Info.Of(hexBuffer("01"))
                val ab = blocking.deriveSharedSecretBlocking(a.privateKey, b.publicKey, info, 32)
                val ba = KeyAgreementAsyncOpsImpl(curve).deriveSharedSecret(b.privateKey, a.publicKey, info, 32)
                assertEquals(ba.toHex(), ab.toHex(), "${curve.curveName}: node and WebCrypto agree")
                a.close()
                b.close()
            }
        }

    /**
     * The raw (EC)DHE premaster a DTLS engine feeds its key schedule is `suspend`, and js has no `runBlocking`.
     * Under Node it must finish without ever suspending, so a synchronous caller can drive it with
     * `startCoroutineUninterceptedOrReturn` and read the value.
     */
    @Test
    fun theRawPremasterSecretNeverSuspendsUnderNode() {
        for (curve in listOf(KeyAgreementCurve.X25519, KeyAgreementCurve.P256)) {
            val ops = (CryptoCapabilities.keyAgreement(curve) as KeyAgreementSupport.Blocking).ops
            val a = ops.generateKeyPairBlocking()
            val b = ops.generateKeyPairBlocking()
            val drive = suspend { ops.deriveTlsPremasterSecret(a.privateKey, b.publicKey) }
            val first = drive.startCoroutineUninterceptedOrReturn(Continuation(EmptyCoroutineContext) {})
            assertFalse(first === COROUTINE_SUSPENDED, "${curve.curveName} premaster suspended")
            val reverse = suspend { ops.deriveTlsPremasterSecret(b.privateKey, a.publicKey) }
            val second = reverse.startCoroutineUninterceptedOrReturn(Continuation(EmptyCoroutineContext) {})
            assertEquals((second as PlatformBuffer).toHex(), (first as PlatformBuffer).toHex(), "both sides agree")
            first.freeNativeMemory()
            second.freeNativeMemory()
            a.close()
            b.close()
        }
    }

    @Test
    fun peerKeysAreValidatedAsOnTheOtherPlatforms() {
        val p256 = (CryptoCapabilities.keyAgreement(KeyAgreementCurve.P256) as KeyAgreementSupport.Blocking).ops
        val mine = p256.generateKeyPairBlocking()
        // 04 || X=1 || Y=1 is not on P-256.
        val offCurve = KeyAgreementPublicKey.of(KeyAgreementCurve.P256, hexBuffer("04" + "00".repeat(31) + "01" + "00".repeat(31) + "01"))
        assertFailsWith<InvalidPublicKey> { p256.deriveSharedSecretBlocking(mine.privateKey, offCurve, Info.None, 16) }
        mine.close()

        val x25519 = (CryptoCapabilities.keyAgreement(KeyAgreementCurve.X25519) as KeyAgreementSupport.Blocking).ops
        val mineX = x25519.generateKeyPairBlocking()
        // u = 0 is a low-order point: the raw secret would be all zeros.
        val lowOrder = KeyAgreementPublicKey.of(KeyAgreementCurve.X25519, hexBuffer("00".repeat(32)))
        assertFailsWith<InvalidPublicKey> { x25519.deriveSharedSecretBlocking(mineX.privateKey, lowOrder, Info.None, 16) }
        mineX.close()
    }

    // --- AES-ECB -------------------------------------------------------------------------------

    @Test
    fun aesEcbFips197BothDirections() {
        val ops = (CryptoCapabilities.aesEcb as AesEcb.Blocking).ops
        val key = AesEcbKey.of(hexBuffer("000102030405060708090a0b0c0d0e0f"))
        val encrypted = ops.encryptBlock(key, hexBuffer("00112233445566778899aabbccddeeff"))
        assertEquals("69c4e0d86a7b0430d8cdb78070b4c55a", encrypted.toHex())
        assertEquals("00112233445566778899aabbccddeeff", ops.decryptBlock(key, encrypted).toHex())
        key.close()
    }

    private fun copyOf(source: ReadBuffer): PlatformBuffer {
        val out = factory.allocate(source.remaining().bytes)
        out.write(source.slice())
        out.resetForRead()
        return out
    }
}
