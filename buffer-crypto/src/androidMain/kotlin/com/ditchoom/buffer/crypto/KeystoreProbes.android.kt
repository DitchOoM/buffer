package com.ditchoom.buffer.crypto

import android.os.Build
import android.security.keystore.KeyProperties
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec
import javax.crypto.KeyAgreement
import kotlin.coroutines.cancellation.CancellationException
import android.security.KeyStoreException as AndroidKeyStoreException

/**
 * The Android Keystore provider's two device probes, each a throwaway key generated and deleted under [monitor], the
 * provider's keystore monitor, so a probe never touches the keystore while a live operation does.
 */
internal class KeystoreProbes(
    private val keyStore: KeyStore,
    private val monitor: Any,
) {
    /**
     * Probes whether the keystore actually backs ECDH P-256 agreement keys in secure hardware:
     * generates a throwaway `PURPOSE_AGREE_KEY` key, confirms its `KeyInfo` level, and runs a full
     * keystore ECDH against a fresh software peer. The end-to-end agreement matters — a device may
     * accept the generation spec and still fail the `KeyAgreement` op, or place the key in a software
     * KeyMint — so generation alone would over-promise. Pre-31 the purpose does not exist. How a failed
     * probe is read is [agreementProbeOutcome].
     */
    fun agreement(): Settlement<AgreementSupport> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return Settlement.Settled(AgreementSupport.NotSupported)
        return synchronized(monitor) {
            val alias = newAlias("probe-ecdh")
            try {
                agreementProbeOutcome {
                    val keyPair =
                        KeyPairGenerator
                            .getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE)
                            .apply {
                                initialize(agreementSpec(alias, StrongBoxRequest.Tee, probeAdvisoryPolicy))
                            }.generateKeyPair()
                    when (placementOfSecurityLevel(keyInfoOf(keyPair.private).securityLevel)) {
                        is KeystorePlacement.NotSecureHardware -> AgreementSupport.NotSupported
                        is KeystorePlacement.SecureHardware ->
                            if (agreesWithSoftwarePeer(keyPair.private)) {
                                AgreementSupport.Supported
                            } else {
                                AgreementSupport.NotSupported
                            }
                    }
                }
            } finally {
                runCatching { keyStore.deleteEntry(alias) }
            }
        }
    }

    /**
     * Generates a throwaway StrongBox key and reports whether StrongBox holds it. Before API 31 the level cannot be
     * read, so a generation that does not throw counts as StrongBox. Any refusal is `false`.
     */
    fun strongBox(): Boolean =
        synchronized(monitor) {
            val alias = newAlias("probe")
            try {
                val keyPair =
                    KeyPairGenerator
                        .getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE)
                        .apply {
                            initialize(ecSpec(alias, StrongBoxRequest.StrongBox, probeAdvisoryPolicy))
                        }.generateKeyPair()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    placementOfSecurityLevel(keyInfoOf(keyPair.private).securityLevel) == KeystorePlacement.StrongBox
                } else {
                    true
                }
            } catch (_: GeneralSecurityException) {
                false
            } catch (
                @Suppress("TooGenericExceptionCaught") _: RuntimeException,
            ) {
                // A ProviderException (StrongBox unavailable, provisioning) or any other unchecked refusal.
                false
            } finally {
                runCatching { keyStore.deleteEntry(alias) }
            }
        }

    private fun agreesWithSoftwarePeer(privateKey: PrivateKey): Boolean {
        val peer =
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(ECGenParameterSpec(SECP256R1)) }
                .generateKeyPair()
        val ka = KeyAgreement.getInstance(ECDH, ANDROID_KEY_STORE)
        ka.init(privateKey)
        ka.doPhase(peer.public, true)
        val secret = ka.generateSecret()
        val ok = secret.size == P256_FIELD_BYTES
        secret.fill(0)
        return ok
    }
}

/** Unbound throwaway-key policy for the probes. */
private val probeAdvisoryPolicy = ResolvedAndroidPolicy.Advisory(HardwareAuthorization { true })

private const val P256_FIELD_BYTES = 32

/**
 * How one agreement [probe] that answered, or failed, is held: the keystore's answer is settled, and a failure is read
 * by [agreementRefusal]. A probe that fails in a way nothing here expects says nothing about the element, so it is
 * undecided too, never a crash of an eligibility question. Cancellation and errors pass through.
 */
internal inline fun agreementProbeOutcome(probe: () -> AgreementSupport): Settlement<AgreementSupport> =
    try {
        Settlement.Settled(probe())
    } catch (e: CancellationException) {
        throw e
    } catch (
        @Suppress("TooGenericExceptionCaught") e: Exception,
    ) {
        agreementRefusal(keystoreFailureFacts(e))
    }

/**
 * What a failed agreement probe's cause [chain] says. Only a refusal of the request itself settles agreement off. One
 * the keystore calls transient is asked again after every retry window. Any other failure may be a keystore that could
 * not answer (before API 33 it publishes nothing to tell), so it is asked again too, until the
 * [UNDECIDED_PROBES]th undecided probe settles agreement off.
 */
internal fun agreementRefusal(chain: List<KeystoreFailureFact>): Settlement<AgreementSupport> {
    val coded = chain.filterIsInstance<KeystoreFailureFact.Coded>().firstOrNull()
    return when {
        coded != null && coded.transientFailure -> Settlement.Unsettled(AgreementSupport.Undecided)
        coded != null && coded.numericErrorCode in requestRefusedCodes ->
            Settlement.Settled(AgreementSupport.NotSupported)
        KeystoreFailureFact.SpecRejected in chain || KeystoreFailureFact.NotOffered in chain ->
            Settlement.Settled(AgreementSupport.NotSupported)
        else -> Settlement.Undecided(AgreementSupport.Undecided, settlesAs = AgreementSupport.NotSupported)
    }
}

/** The keystore codes that refuse the request itself, rather than report a failure to serve it. */
private val requestRefusedCodes =
    setOf(AndroidKeyStoreException.ERROR_UNIMPLEMENTED, AndroidKeyStoreException.ERROR_INCORRECT_USAGE)
