package com.ditchoom.buffer.crypto

import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * What the Apple stack must do where the Secure Enclave *cannot* serve ECDH — the other half of
 * "eligibility is probed, not assumed" (the hardware half is [EnclaveKeyAgreementTest]).
 *
 * Three states, each with its own honest answer: a curve the Enclave never backs (X25519) is
 * refused outright; an element whose generate-and-agree probe fails refuses rather than serving
 * ECDH at a silently weaker custody; and hardware with no Enclave at all (the iOS simulator)
 * degrades to the software store — still functional, never claiming hardware. (An Enclave that is
 * present but refuses the probe is a typed store failure instead; see [KeychainStoreHardeningTest].)
 */
class EnclaveAgreementEligibilityTest {
    private val storeName = "bcks-kex-gate-${Random.nextInt(Int.MAX_VALUE)}"

    private fun store(): KeyStore = CryptoCapabilities.keyStore(KeyStoreConfig(name = storeName))

    @Test
    fun ineligibleCurvesAreRefused() =
        runTest {
            val provider = usableEnclaveProvider() ?: return@runTest
            // X25519 has no Secure Enclave backing on any OS version, whatever the P-256 probe said.
            assertTrue(!provider.eligible(ProtectedKeyAlgorithm.X25519), "X25519 is never Enclave-backed")
            assertFailsWith<HardwareKeyException.AlgorithmNotEligible> {
                provider.generateKeyAgreement(KeyAgreementCurve.X25519, ProtectedKeySpec())
            }
            assertFailsWith<HardwareKeyException.AlgorithmNotEligible> {
                store().getOrGenerateKeyAgreement("x25519-kex", KeyAgreementCurve.X25519)
            }
        }

    @Test
    fun anElementThatCannotAgreeRefusesRatherThanOverPromising() =
        runTest {
            val provider = usableEnclaveProvider() ?: return@runTest
            if (provider.eligible(ProtectedKeyAlgorithm.EcdhP256)) return@runTest
            // Enclave signing resolved but the generate-and-agree probe did not: ECDH must be refused with what the
            // probe found, never served at a silently weaker custody.
            val found =
                assertFailsWith<HardwareKeyException> { provider.requireEligible(ProtectedKeyAlgorithm.EcdhP256) }
            val refusals =
                listOf(
                    assertFailsWith<HardwareKeyException> {
                        provider.generateKeyAgreement(KeyAgreementCurve.P256, ProtectedKeySpec())
                    },
                    assertFailsWith<HardwareKeyException> {
                        store().getOrGenerateKeyAgreement("unsupported-kex", KeyAgreementCurve.P256)
                    },
                )
            refusals.forEach { assertEquals(found::class, it::class) }
        }

    /** Only the element's own no sends a caller to software: a probe that could not answer is reported as that. */
    @Test
    fun aProbeWithoutAnAnswerIsThatFailureNotAnIneligibleAlgorithm() =
        runTest {
            assertRefusedWith<HardwareKeyException.TransientHardwareFailure> {
                throw HardwareKeyException.SecureElementUnavailable()
            }
            assertRefusedWith<HardwareKeyException.TransientHardwareFailure> {
                throw IllegalStateException("a failure nothing expects")
            }
            assertRefusedWith<HardwareKeyException.DeviceLocked> { throw HardwareKeyException.DeviceLocked() }
            assertRefusedWith<HardwareKeyException.AlgorithmNotEligible> {
                throw HardwareKeyException.AccessDenied()
            }
            assertRefusedWith<HardwareKeyException.AlgorithmNotEligible> {
                throw InvalidPublicKey(KeyAgreementCurve.P256)
            }
            assertRefusedWith<HardwareKeyException.AlgorithmNotEligible> { AgreementSupport.NotSupported }
        }

    private suspend inline fun <reified E : Throwable> assertRefusedWith(noinline probe: () -> AgreementSupport) {
        val provider = SecureEnclaveHardwareKeyProvider { enclaveAgreementOutcome(probe) }
        val store = AppleKeychainKeyStore(provider, "bcks-never-reached")
        assertTrue(!provider.eligible(ProtectedKeyAlgorithm.EcdhP256))
        assertFailsWith<E> { provider.generateKeyAgreement(KeyAgreementCurve.P256, ProtectedKeySpec()) }
        assertFailsWith<E> { store.getOrGenerateKeyAgreement("never", KeyAgreementCurve.P256) }
        assertFailsWith<E> { store.custodyFor(ProtectedKeyAlgorithm.EcdhP256) }
        assertFailsWith<E> { provider.requireTier(ProtectedKeyAlgorithm.EcdhP256, CustodyTier.Hardware) }
        assertFailsWith<E> { store.requireTier(ProtectedKeyAlgorithm.EcdhP256, CustodyTier.Hardware) }
    }

    @Test
    fun aCancelledProbeIsNotAnAnswer() {
        assertFailsWith<CancellationException> { enclaveAgreementOutcome { throw CancellationException("cancelled") } }
    }

    @Test
    fun withoutAnEnclaveTheStoreDegradesToAnHonestSoftwareTier() =
        runTest {
            if (appleEnclaveProbe() != EnclaveProbe.NotPresent) return@runTest
            // iOS simulator: keyStore() falls back to the software store. Key agreement still works
            // there — it just must never claim hardware custody.
            val s = store()
            val alias = "degraded-kex"
            val pair = s.getOrGenerateKeyAgreement(alias, KeyAgreementCurve.P256)
            try {
                assertEquals(KeyProvenance.Software, pair.privateKey.provenance)
                assertTrue(
                    s.custodyFor(ProtectedKeyAlgorithm.EcdhP256).tier < CustodyTier.Hardware,
                    "a store without an Enclave must not report hardware custody",
                )
                assertFailsWith<InsufficientKeyCustody> {
                    s.requireTier(ProtectedKeyAlgorithm.EcdhP256, CustodyTier.Hardware)
                }
            } finally {
                pair.close()
                s.delete(alias)
            }
        }
}
