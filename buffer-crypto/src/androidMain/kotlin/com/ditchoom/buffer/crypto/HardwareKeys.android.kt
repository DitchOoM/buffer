@file:Suppress("MatchingDeclarationName") // MPP platform-suffixed actual file

package com.ditchoom.buffer.crypto

import android.os.Build
import android.security.KeyStoreException
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import android.security.keystore.UserNotAuthenticatedException
import androidx.biometric.BiometricPrompt
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.ProviderException
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import kotlin.time.TimeSource

/*
 * Android Keystore hardware-backed key provider.
 *
 * Keys are *generated inside* the AndroidKeyStore (`setIsStrongBoxBacked(true)` when a StrongBox
 * secure element is present, falling back to the TEE otherwise) and never leave it: the gated
 * closures drive a JCA `Cipher` / `Signature` over the keystore key handle, so the secret bytes are
 * never in process memory. Only the keystore-generated 12-byte GCM nonce and the JDK-required DER
 * signature bytes cross the JCA boundary as arrays — the payload itself streams buffer→cipher→buffer
 * through the shared [finalInto] / [openInto] plumbing, identical to the in-memory AES-GCM path.
 *
 * Eligibility mirrors what a secure element actually backs: AES-256/128-GCM, ECDSA P-256, and — on
 * API 31+ where the keystore honors `PURPOSE_AGREE_KEY` (probed, not inferred from the API level) —
 * ECDH P-256 key agreement. (Ed25519 / P-384 / P-521 / X25519 are not offered — see [eligible].)
 *
 * **Robustness shape (all driven by real device behaviour):**
 *  - **A refused StrongBox generation falls back to the TEE, with the reason on the key.** A device
 *    that lacks (or under-provisions) a secure element does not reliably throw
 *    [StrongBoxUnavailableException]: it may refuse with a keystore code instead (see
 *    [strongBoxRefusal]). A *transient* refusal (StrongBox busy) is asked of StrongBox once more
 *    ([STRONGBOX_ATTEMPTS] attempts in all), so a moment's contention does not settle a key in the TEE
 *    for life; after that, and for every other refusal, the key is made in the TEE and carries
 *    [SecureElementFallback.ToWeakerSecureTier] naming why. Only a failure of the TEE generation itself throws.
 *  - **Every key reports its own custody.** After each generation and reattach the provider reads
 *    the key's `KeyInfo` security level. A key it just generated must be in secure hardware (TEE,
 *    StrongBox, or secure hardware of an unnamed kind, which counts at the TEE floor); one the keystore
 *    placed anywhere else (a software KeyMint behind a compatibility layer, a level it will not name)
 *    is deleted and refused with [InsufficientKeyCustody]. A key persisted earlier is never deleted:
 *    outside secure hardware it is handed out as [KeyCustody.NonExportable.Software]. The custody on
 *    each key is what its `KeyInfo` says, never what was requested.
 *  - **The keystore generates the GCM IV.** AES keys are *randomized-encryption-required* (the JCA
 *    default), so `Cipher.init(ENCRYPT_MODE, key)` makes the keystore mint a fresh IV; the seal reads
 *    it back via [Cipher.getIV] and frames `nonce ‖ ciphertext ‖ tag`. The library never supplies a
 *    seal IV — a single reused GCM nonce is catastrophic, and letting the element choose matches
 *    Signal / Tink / AndroidX.
 *  - **The provider's own custody is the floor.** Which element holds a key is known only per key,
 *    so [custody] is the TEE floor every generated key is guaranteed, and a StrongBox key says so on
 *    its own [KeyCustody]. The deprecated [dedicatedSecureElement] keeps its one-time StrongBox probe.
 *  - **All keystore access is serialized + off the calling thread.** AndroidKeyStore is not
 *    thread-safe and StrongBox ops are slow, so generation and every per-op cipher/signature run
 *    under a [Mutex] on [Dispatchers.Default]. A persistent get-or-generate looks the alias up and
 *    generates in one such section ([getOrGenerateEntry]), so two callers in this process cannot both
 *    generate under one alias. The auth gate ([HardwareAuthorization.authorize]) is evaluated
 *    *outside* the lock — a biometric prompt must not hold the keystore mutex.
 *
 * **User authentication** is a [ResolvedAndroidPolicy], fixed at generation:
 *  - [ResolvedAndroidPolicy.Advisory] — the base provider's keys: no OS binding, the
 *    [HardwareAuthorization] gate is evaluated before every op (the pre-biometrics behavior).
 *  - [ResolvedAndroidPolicy.Session] — via [userAuthenticated]: the key is generated with
 *    `setUserAuthenticationRequired(true)` + a validity window (`setUserAuthenticationParameters`
 *    on API 30+, the deprecated validity-duration seconds on 28/29), so the *keystore* refuses a
 *    stale op with `UserNotAuthenticatedException`. The provider then prompts through the
 *    captured [BiometricAuthorization] and retries exactly once — an already-authenticated user
 *    is never re-prompted.
 *  - [ResolvedAndroidPolicy.PerUse] — via [userAuthenticated]: auth-per-use binding (timeout 0 /
 *    validity -1), which Android only honors through a `BiometricPrompt.CryptoObject` wrapping
 *    the exact `Cipher`/`Signature` — which is exactly why [userAuthenticated] demands a
 *    [BiometricAuthorization] at the type level (the library ships [BiometricPromptAuthenticator]).
 */
internal class AndroidKeystoreHardwareKeyProvider(
    private val keyStore: KeyStore,
    /** Where keystore work runs, off the caller's thread. */
    private val keystoreDispatcher: CoroutineDispatcher,
    private val discarded: DiscardedKeys = DiscardedKeys(keyStore),
    probeAgreement: (KeystoreProbes) -> Settlement<AgreementSupport> = KeystoreProbes::agreement,
) : HardwareKeyProvider,
    ProbedEligibility {
    private val gcmTagBits = AEAD_TAG_BYTES * Byte.SIZE_BITS

    /**
     * Serializes suspend keystore ops (so only one [Dispatchers.Default] worker is ever blocked on a
     * slow StrongBox round-trip at a time). [keystoreMonitor] additionally excludes the non-suspend
     * probes ([KeystoreProbes]) — which can't take the suspend [Mutex] — so a probe and live ops never
     * touch the keystore concurrently. Lock order is always Mutex → monitor; the probe takes only the
     * monitor, so there is no cycle.
     */
    private val keystoreLock = Mutex()
    private val keystoreMonitor = Any()
    private val probes = KeystoreProbes(keyStore, keystoreMonitor)

    /**
     * `true` once a `setIsStrongBoxBacked(true)` generation succeeds and, on API 31+, the throwaway key
     * reports `SECURITY_LEVEL_STRONGBOX`. Probed once per provider. A particular key may still be made
     * in the TEE, which its own [KeyCustody] reports.
     */
    @Suppress("OVERRIDE_DEPRECATION")
    override val dedicatedSecureElement: Boolean by lazy { probes.strongBox() }

    /** The TEE floor every key this provider generates is guaranteed; a StrongBox key reports so on its own custody. */
    override val custody: KeyCustody.NonExportable.Hardware get() = teeFloor

    /**
     * `true` once a `PURPOSE_AGREE_KEY` generation lands in secure hardware *and* a full keystore
     * ECDH against a software peer succeeds. Probed (generate-and-agree with a throwaway key) rather
     * than inferred from the API level: `PURPOSE_AGREE_KEY` exists from API 31, but whether the
     * device's KeyMint actually implements agreement in hardware — rather than in a software KeyMint
     * behind a compatibility layer — is exactly what devices diverge on. How a failed probe is read is
     * [agreementRefusal].
     */
    private val agreementSupport =
        SettlingLazy(PROBE_RETRY_AFTER, TimeSource.Monotonic, UNDECIDED_PROBES) { probeAgreement(probes) }

    override fun eligible(alg: ProtectedKeyAlgorithm): Boolean =
        when (alg) {
            ProtectedKeyAlgorithm.AesGcm, ProtectedKeyAlgorithm.EcdsaP256 -> true
            ProtectedKeyAlgorithm.EcdhP256 -> agreementSupport.get().supported
            else -> false
        }

    override fun requireEligible(alg: ProtectedKeyAlgorithm) {
        when (alg) {
            ProtectedKeyAlgorithm.AesGcm, ProtectedKeyAlgorithm.EcdsaP256 -> Unit
            ProtectedKeyAlgorithm.EcdhP256 -> agreementSupport.get().requireSupported()
            else -> throw HardwareKeyException.AlgorithmNotEligible()
        }
    }

    override suspend fun generateAesGcm(spec: ProtectedKeySpec): AesGcmKey =
        generateAesGcmBound(ResolvedAndroidPolicy.Advisory(spec.authorization), spec.aesKeySizeBits)

    override suspend fun generateSigning(
        scheme: SignatureScheme,
        spec: ProtectedKeySpec,
    ): SigningKey = generateSigningBound(ResolvedAndroidPolicy.Advisory(spec.authorization), scheme)

    override suspend fun generateKeyAgreement(
        curve: KeyAgreementCurve,
        spec: ProtectedKeySpec,
    ): KeyAgreementKeyPair {
        // Only ECDH P-256, and only where the keystore-probed PURPOSE_AGREE_KEY support holds
        // (API 31+). X25519 has no AndroidKeyStore agreement backing on any API level.
        if (curve != KeyAgreementCurve.P256) throw HardwareKeyException.AlgorithmNotEligible()
        requireEligible(ProtectedKeyAlgorithm.EcdhP256)
        val policy = ResolvedAndroidPolicy.Advisory(spec.authorization)
        val alias = newAlias("ecdh")
        val placed = ephemeralOp(alias) { generateAgreementKeyPair(alias, policy) }
        val publicKey = KeyAgreementPublicKey.of(curve, uncompressedPoint(placed.key.public as ECPublicKey))
        // Ephemeral: the scratch alias is deleted when the returned pair (or its private key) is closed.
        return buildKeyAgreementPair(
            placed.key.private,
            publicKey,
            policy,
            placed.placement,
            onClose = { runCatching { keyStore.deleteEntry(alias) } },
        )
    }

    /**
     * Wraps an AndroidKeystore ECDH private-key handle as a [KeyAgreementKeyPair] gated by
     * [policy]. The [ResolvedAndroidPolicy.Session] arm is the only OS-bound one reachable for key
     * agreement: `BiometricPrompt.CryptoObject` has no `KeyAgreement` overload, so a per-derive
     * (`PerUse`) agreement key cannot be bound on Android — the type system already prevents it (the
     * `UserAuthenticatedKeyProvider.generateKeyAgreement` surface takes only
     * [UserAuthenticationPolicy.Windowed], and this provider is not a [PerUseAgreementCapable]), and
     * [gatedAgreementDh] rejects a stray `PerUse` defensively.
     */
    internal fun buildKeyAgreementPair(
        privateKey: PrivateKey,
        publicKey: KeyAgreementPublicKey,
        policy: ResolvedAndroidPolicy,
        placement: KeyPlacement,
        onClose: () -> Unit,
    ): KeyAgreementKeyPair {
        val curve = publicKey.curve
        val agreementPrivateKey =
            ProtectedKeyAgreementPrivateKey(
                curve = curve,
                custody = placement.custody,
                secureElementFallback = placement.fallback,
                gatedDh = { peer ->
                    require(peer.curve == curve) { "private/public key curve mismatch" }
                    // Peer-point conversion happens outside the keystore lock; a malformed or
                    // off-curve point is rejected before the element is ever touched.
                    val jcaPeer = p256PublicKey(peer.encoded)
                    gatedAgreementDh(policy) { keystoreOp { agreeP256(privateKey, jcaPeer) } }
                },
                onClose = onClose,
            )
        return keyAgreementKeyPairOf(curve, agreementPrivateKey, publicKey)
    }

    /**
     * Runs one keystore ECDH [dh] under the key's [policy] — the agreement analogue of [gatedOp],
     * minus the `CryptoObject` path (a `KeyAgreement` cannot be wrapped, and no per-derive agreement
     * key exists here):
     *  - [ResolvedAndroidPolicy.Advisory]: gate first, then one shot.
     *  - [ResolvedAndroidPolicy.Session]: one shot; on a stale keystore auth window
     *    ([HardwareKeyException.UserAuthenticationRequired]), prompt once (no `CryptoObject`) and
     *    retry once — the derive re-runs [agreeP256] fresh.
     *  - [ResolvedAndroidPolicy.PerUse]: unreachable for agreement; refused rather than silently
     *    downgraded to an unbound derive.
     */
    private suspend fun <T> gatedAgreementDh(
        policy: ResolvedAndroidPolicy,
        dh: suspend () -> T,
    ): T =
        when (policy) {
            is ResolvedAndroidPolicy.Advisory -> {
                if (!policy.gate.authorize()) throw AuthorizationFailed()
                dh()
            }

            is ResolvedAndroidPolicy.Session ->
                try {
                    dh()
                } catch (_: HardwareKeyException.UserAuthenticationRequired) {
                    if (!policy.unlock()) throw AuthorizationFailed()
                    dh()
                }

            is ResolvedAndroidPolicy.PerUse -> throw HardwareKeyException.AlgorithmNotEligible()
        }

    /**
     * Generates an OS-bound ECDH P-256 agreement key under [policy] (a [UserAuthenticationPolicy.Windowed]
     * → [ResolvedAndroidPolicy.Session] binding). Ephemeral: the scratch alias is deleted on close.
     * The `Windowed` bound at the [UserAuthenticatedKeyProvider] surface is what keeps a `PerUse`
     * agreement request from ever reaching here.
     */
    internal suspend fun generateKeyAgreementBound(policy: ResolvedAndroidPolicy): KeyAgreementKeyPair {
        requireEligible(ProtectedKeyAlgorithm.EcdhP256)
        val alias = newAlias("ecdh")
        val placed = ephemeralOp(alias) { generateAgreementKeyPair(alias, policy) }
        val publicKey =
            KeyAgreementPublicKey.of(KeyAgreementCurve.P256, uncompressedPoint(placed.key.public as ECPublicKey))
        return buildKeyAgreementPair(
            placed.key.private,
            publicKey,
            policy,
            placed.placement,
            onClose = { runCatching { keyStore.deleteEntry(alias) } },
        )
    }

    /** Generates an AES-GCM keystore key under [policy] — the shared path for unbound and OS-bound keys. */
    internal suspend fun generateAesGcmBound(
        policy: ResolvedAndroidPolicy,
        aesKeySizeBits: Int,
    ): AesGcmKey {
        requireValidAesSize(aesKeySizeBits)
        val alias = newAlias("aes")
        val placed = ephemeralOp(alias) { generateAesKey(alias, aesKeySizeBits, policy) }
        // Ephemeral: the scratch alias is deleted when the returned key is closed.
        return buildAesGcmKey(
            placed.key,
            aesKeySizeBits,
            policy,
            placed.placement,
            onClose = { runCatching { keyStore.deleteEntry(alias) } },
        )
    }

    /**
     * Wraps an AndroidKeystore AES-GCM [key] handle as an [AesGcmKey]. Shared by the ephemeral
     * provider ([generateAesGcmBound], a scratch alias deleted on close) and the persistent
     * [AndroidKeystoreKeyStore] (a named alias whose [onClose] is a no-op, so the stored key survives
     * close). The seal/open closures drive a JCA `Cipher` over the keystore handle exactly as before —
     * the only difference between the two callers is the [onClose] lifecycle.
     */
    internal fun buildAesGcmKey(
        key: SecretKey,
        sizeBits: Int,
        policy: ResolvedAndroidPolicy,
        placement: KeyPlacement,
        onClose: () -> Unit,
    ): AesGcmKey =
        ProtectedAesGcmKey(
            sizeBits = sizeBits,
            custody = placement.custody,
            secureElementFallback = placement.fallback,
            gatedSeal = { aad, plaintext, factory ->
                gatedOp(
                    policy = policy,
                    create = {
                        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
                        // Randomized-encryption-required (the JCA default) ⇒ the keystore generates
                        // a fresh 12-byte GCM IV at init; read it back and frame it ahead of the
                        // ciphertext.
                        cipher.init(Cipher.ENCRYPT_MODE, key)
                        cipher
                    },
                    wrap = { BiometricPrompt.CryptoObject(it) },
                    use = { cipher ->
                        val nonce = cipher.iv
                        aad?.let { cipher.updateAADRemaining(it.slice()) }
                        val plaintextView = plaintext.slice()
                        val out = factory.allocate(nonce.size + plaintextView.remaining() + AEAD_TAG_BYTES)
                        out.writeBytes(nonce)
                        finalInto(cipher, plaintextView, out)
                        out.resetForRead()
                        out
                    },
                )
            },
            gatedOpen = { nonce, aad, ciphertextAndTag, factory ->
                requireNonce(nonce)
                requireTagged(ciphertextAndTag)
                gatedOp(
                    policy = policy,
                    create = {
                        val cipher = Cipher.getInstance(AES_GCM_TRANSFORM)
                        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(gcmTagBits, nonceBytes(nonce.slice())))
                        cipher
                    },
                    wrap = { BiometricPrompt.CryptoObject(it) },
                    use = { cipher ->
                        aad?.let { cipher.updateAADRemaining(it.slice()) }
                        val ctView = ciphertextAndTag.slice()
                        val out = factory.allocate(maxOf(0, ctView.remaining() - AEAD_TAG_BYTES))
                        openInto(cipher, ctView, out)
                        out.resetForRead()
                        out
                    },
                )
            },
            onClose = onClose,
        )

    /** Generates an ECDSA-P256 keystore key under [policy] — the shared path for unbound and OS-bound keys. */
    internal suspend fun generateSigningBound(
        policy: ResolvedAndroidPolicy,
        scheme: SignatureScheme,
    ): SigningKey {
        requireEligible(scheme.toProtectedKeyAlgorithm())
        val alias = newAlias("ec")
        val placed = ephemeralOp(alias) { generateEcKeyPair(alias, policy) }
        val verifyKey = VerifyKey.ecdsaP256(uncompressedPoint(placed.key.public as ECPublicKey))
        // Ephemeral: the scratch alias is deleted when the returned key is closed.
        return buildSigningKey(
            placed.key.private,
            verifyKey,
            policy,
            placed.placement,
            onClose = { runCatching { keyStore.deleteEntry(alias) } },
        )
    }

    /**
     * Wraps an AndroidKeystore EC private-key handle ([privateKey], with its captured [verifyKey]) as
     * a [SigningKey]. Shared by the ephemeral provider ([generateSigningBound]) and the persistent
     * [AndroidKeystoreKeyStore]; the sign closure drives a JCA `Signature` over the keystore handle,
     * and only [onClose] differs (scratch-alias delete vs. a no-op that keeps the stored key).
     */
    internal fun buildSigningKey(
        privateKey: PrivateKey,
        verifyKey: VerifyKey,
        policy: ResolvedAndroidPolicy,
        placement: KeyPlacement,
        onClose: () -> Unit,
    ): SigningKey =
        ProtectedSigningKey(
            scheme = SignatureScheme.EcdsaP256,
            custody = placement.custody,
            secureElementFallback = placement.fallback,
            gatedSign = { message, factory ->
                gatedOp(
                    policy = policy,
                    create = {
                        Signature.getInstance(ECDSA_SHA256).apply { initSign(privateKey) }
                    },
                    wrap = { BiometricPrompt.CryptoObject(it) },
                    use = { signer ->
                        signer.update(message.slice().remainingBytes())
                        val der = signer.sign()
                        val out: PlatformBuffer = factory.allocate(der.size)
                        out.writeBytes(der)
                        out.resetForRead()
                        out
                    },
                )
            },
            verifyKey = verifyKey,
            onClose = onClose,
        )

    // --- persistent alias lifecycle (drives AndroidKeystoreKeyStore) -------------------------------
    //
    // A persistent key lives under a caller-named keystore alias (already namespaced by the store) and
    // is NOT deleted on close — onClose = {} — so it survives process restart until an explicit
    // delete. Metadata (kind + public key) is intrinsic to the keystore entry, so there is no sidecar.

    /**
     * The key under [alias] when it holds [expected], or one [generate]d under it when the keystore has none. The
     * lookup and the generation run in one keystore critical section, so no other caller of this provider can generate
     * under [alias] in between: two racing get-or-generates end with one key, and a generation that fails deletes only
     * what it made. [reattach] and [generate] run inside that section and must not enter it again.
     */
    internal suspend fun <K : Any> getOrGenerateEntry(
        alias: String,
        expected: ProtectedKeyAlgorithm,
        reattach: () -> K?,
        generate: () -> K,
    ): AliasEntry<K> =
        keystoreOp {
            when (val stored = mappingStoreFailures { storedAlgorithm(alias) }) {
                null -> AliasEntry.Generated(generate())
                expected -> AliasEntry.Attached(mappingStoreFailures { reattach() } ?: throw reattachFailed())
                else -> AliasEntry.HoldsOther(stored)
            }
        }

    /** Generates a persistent ECDSA-P256 key under [alias]; onClose is a no-op (the stored key survives). */
    internal fun generatePersistentSigningEntry(
        alias: String,
        spec: ProtectedKeySpec,
    ): SigningKey {
        val policy = ResolvedAndroidPolicy.Advisory(spec.authorization)
        val placed = generateEcKeyPair(alias, policy)
        val verifyKey = VerifyKey.ecdsaP256(uncompressedPoint(placed.key.public as ECPublicKey))
        return buildSigningKey(placed.key.private, verifyKey, policy, placed.placement, onClose = {})
    }

    /** Generates a persistent AES-GCM key under [alias]; onClose is a no-op (the stored key survives). */
    internal fun generatePersistentAesGcmEntry(
        alias: String,
        spec: ProtectedKeySpec,
    ): AesGcmKey {
        requireValidAesSize(spec.aesKeySizeBits)
        val policy = ResolvedAndroidPolicy.Advisory(spec.authorization)
        val placed = generateAesKey(alias, spec.aesKeySizeBits, policy)
        return buildAesGcmKey(placed.key, spec.aesKeySizeBits, policy, placed.placement, onClose = {})
    }

    /** Generates a persistent ECDH P-256 agreement key under [alias]; onClose is a no-op (the stored key survives). */
    internal fun generatePersistentKeyAgreementEntry(
        alias: String,
        spec: ProtectedKeySpec,
    ): KeyAgreementKeyPair {
        val policy = ResolvedAndroidPolicy.Advisory(spec.authorization)
        val placed = generateAgreementKeyPair(alias, policy)
        val publicKey =
            KeyAgreementPublicKey.of(KeyAgreementCurve.P256, uncompressedPoint(placed.key.public as ECPublicKey))
        return buildKeyAgreementPair(placed.key.private, publicKey, policy, placed.placement, onClose = {})
    }

    /** [reattachSigningEntry] in its own keystore critical section. */
    internal suspend fun reattachSigning(
        alias: String,
        spec: ProtectedKeySpec,
    ): SigningKey? = storeOp { reattachSigningEntry(alias, spec) }

    /** [reattachKeyAgreementEntry] in its own keystore critical section. */
    internal suspend fun reattachKeyAgreement(
        alias: String,
        spec: ProtectedKeySpec,
    ): KeyAgreementKeyPair? = storeOp { reattachKeyAgreementEntry(alias, spec) }

    /** [reattachAesGcmEntry] in its own keystore critical section. */
    internal suspend fun reattachAesGcm(
        alias: String,
        spec: ProtectedKeySpec,
    ): AesGcmKey? = storeOp { reattachAesGcmEntry(alias, spec) }

    /**
     * Re-attaches to a persisted signing key under [alias], or `null` if the alias is absent or holds a key of another
     * kind (an AES entry, an agreement key, a key this store never writes). The gate is [spec]'s advisory
     * authorization; onClose is a no-op. A lookup that fails, or an entry the keystore found and then could not
     * return, is a typed [com.ditchoom.buffer.crypto.KeyStoreException], never `null`.
     */
    internal fun reattachSigningEntry(
        alias: String,
        spec: ProtectedKeySpec,
    ): SigningKey? {
        if (!loadable(alias, ProtectedKeyAlgorithm.EcdsaP256)) return null
        val privateEntry = privateEntry(alias)
        val placement = reattachedPlacement(privateEntry.privateKey)
        val verifyKey = VerifyKey.ecdsaP256(uncompressedPoint(entryPublicKey(privateEntry)))
        return buildSigningKey(
            privateEntry.privateKey,
            verifyKey,
            ResolvedAndroidPolicy.Advisory(spec.authorization),
            placement,
            onClose = {},
        )
    }

    /** Re-attaches to a persisted agreement key under [alias], as [reattachSigningEntry] does for signing keys. */
    internal fun reattachKeyAgreementEntry(
        alias: String,
        spec: ProtectedKeySpec,
    ): KeyAgreementKeyPair? {
        if (!loadable(alias, ProtectedKeyAlgorithm.EcdhP256)) return null
        val privateEntry = privateEntry(alias)
        val placement = reattachedPlacement(privateEntry.privateKey)
        val point = uncompressedPoint(entryPublicKey(privateEntry))
        val publicKey = KeyAgreementPublicKey.of(KeyAgreementCurve.P256, point)
        return buildKeyAgreementPair(
            privateEntry.privateKey,
            publicKey,
            ResolvedAndroidPolicy.Advisory(spec.authorization),
            placement,
            onClose = {},
        )
    }

    /** Re-attaches to a persisted AES-GCM key under [alias], as [reattachSigningEntry] does for signing keys. */
    internal fun reattachAesGcmEntry(
        alias: String,
        spec: ProtectedKeySpec,
    ): AesGcmKey? {
        if (!loadable(alias, ProtectedKeyAlgorithm.AesGcm)) return null
        val secretKey =
            (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey ?: throw reattachFailed()
        val placement = reattachedPlacement(secretKey)
        val sizeBits = aesKeySizeBits(secretKey)
        return buildAesGcmKey(
            secretKey,
            sizeBits,
            ResolvedAndroidPolicy.Advisory(spec.authorization),
            placement,
            onClose = {},
        )
    }

    /**
     * Whether [alias] holds a key of [expected], from [lookup], before its entry is read: the platform's `getEntry`
     * answers `null` for a keystore error as well as for no key, so it cannot say "absent" on its own.
     */
    private fun loadable(
        alias: String,
        expected: ProtectedKeyAlgorithm,
    ): Boolean =
        when (val verdict = loadVerdict(keyLookup(alias), expected)) {
            LoadVerdict.Load -> true
            LoadVerdict.NoSuchKey -> false
            is LoadVerdict.Refuse -> throw verdict.failure
        }

    /** The private entry the lookup found under [alias]; a keystore that then cannot return it is a store failure. */
    private fun privateEntry(alias: String): KeyStore.PrivateKeyEntry =
        keyStore.getEntry(alias, null) as? KeyStore.PrivateKeyEntry ?: throw reattachFailed()

    private fun entryPublicKey(entry: KeyStore.PrivateKeyEntry): ECPublicKey =
        entry.certificate.publicKey as? ECPublicKey ?: throw com.ditchoom.buffer.crypto.KeyStoreException
            .CorruptEntry()

    /** [lookup] for every read of [alias], after a refused key this provider could not delete is dealt with. */
    private fun keyLookup(alias: String): EntryLookup {
        discarded.clearOrRefuse(alias)
        return lookup(alias)
    }

    /**
     * What `KeyStore.getKey` says is under [alias]. The lookup goes through `getKey`, not `containsAlias`: from API 31
     * (keystore2) `containsAlias` answers `false` for any keystore error (android-36
     * `AndroidKeyStoreSpi.getKeyMetadata` logs and returns `null`), while `getKey` answers `null` only for
     * `KEY_NOT_FOUND` and throws otherwise. On API 28–30 (keystore1) `getKey` itself asks `contains` first, which
     * answers `false` for a keystore that could not answer, so there a stored key can be reported absent; see
     * `SECURITY.md`.
     */
    private fun lookup(alias: String): EntryLookup =
        try {
            when (val key = keyStore.getKey(alias, null)) {
                null -> EntryLookup.Absent
                is PrivateKey ->
                    privateEntryLookup(
                        ecParamsOf(key) ?: (keyStore.getCertificate(alias)?.publicKey as? ECPublicKey)?.params,
                    ) { keystorePurposes(key) }
                is SecretKey -> EntryLookup.Secret
                else -> EntryLookup.OtherType
            }
        } catch (e: java.security.UnrecoverableKeyException) {
            EntryLookup.Unloadable(e.cause is KeyStoreException)
        } catch (_: java.security.KeyStoreException) {
            EntryLookup.Unloadable(keystoreFailed = true)
        }

    /**
     * The [ProtectedKeyAlgorithm] stored under [alias], or `null` only when the keystore says no key is there (which
     * before API 31 it can say of a key it failed to look up; see [lookup]). Every other answer refuses (see
     * [entryVerdict]): nothing is generated over an alias the keystore said it could not read.
     */
    private fun storedAlgorithm(alias: String): ProtectedKeyAlgorithm? =
        when (val verdict = entryVerdict(keyLookup(alias))) {
            EntryVerdict.Empty -> null
            is EntryVerdict.Holds -> verdict.algorithm
            is EntryVerdict.Refuse -> throw verdict.failure
        }

    /** Whether any keystore entry exists under [alias]; a keystore that cannot answer throws, never answers `false`. */
    internal suspend fun containsAlias(alias: String): Boolean = storeOp { entryPresent(keyLookup(alias)) }

    /** Deletes [alias]; `true` if an entry was removed, `false` if none existed, a typed failure when unknown. */
    internal suspend fun deleteAlias(alias: String): Boolean =
        storeOp {
            if (entryPresent(lookup(alias))) {
                try {
                    keyStore.deleteEntry(alias)
                } catch (_: java.security.KeyStoreException) {
                    throw deleteRefused()
                }
                discarded.forget(alias)
                true
            } else {
                // Not proof the key is gone (see [lookup]), so a refusal of it stands.
                false
            }
        }

    /**
     * Every keystore alias beginning with [prefix] (the store's namespace). The platform ends its
     * listing early, without an error, when the keystore fails partway (`AndroidKeyStoreSpi` logs the
     * failure and returns an empty batch), so a listing can miss aliases; [containsAlias] and the loads
     * answer per alias and do throw. Refused keys are deleted first; one the keystore still will not delete is not a
     * stored key, so it is left out.
     */
    internal suspend fun listAliases(prefix: String): Set<String> =
        storeOp {
            val refused = discarded.clear()
            keyStore.aliases().toList().filterTo(mutableSetOf()) { it.startsWith(prefix) && it !in refused }
        }

    /** The bit length of an AndroidKeystore AES [key] handle, read back from its [KeyInfo]. */
    private fun aesKeySizeBits(key: SecretKey): Int {
        val factory = SecretKeyFactory.getInstance(key.algorithm, ANDROID_KEY_STORE)
        return (factory.getKeySpec(key, KeyInfo::class.java) as KeyInfo).keySize
    }

    // --- user-authentication policy dispatch -------------------------------------------------------

    /**
     * Runs one keystore op under the key's resolved user-auth [policy]. [create] initializes the
     * JCA handle (`Cipher`/`Signature`) and [use] drives it to completion — both inside
     * [keystoreOp]; the prompt (when any) happens strictly *outside* the keystore lock.
     *
     *  - [ResolvedAndroidPolicy.Advisory]: gate first, then one shot.
     *  - [ResolvedAndroidPolicy.Session]: one shot; when the keystore reports the auth window
     *    stale ([HardwareKeyException.UserAuthenticationRequired], mapped from
     *    `UserNotAuthenticatedException`), prompt once and retry once — a fresh handle, because
     *    the stale one is unusable.
     *  - [ResolvedAndroidPolicy.PerUse]: initialize the handle, authorize *that exact handle* via
     *    `CryptoObject`, then drive it. The variant carries its [BiometricAuthorization] by
     *    construction — resolved at generation, so no cast and no nullable state here.
     */
    private suspend fun <C : Any, T> gatedOp(
        policy: ResolvedAndroidPolicy,
        create: () -> C,
        wrap: (C) -> BiometricPrompt.CryptoObject,
        use: (C) -> T,
    ): T =
        when (policy) {
            is ResolvedAndroidPolicy.Advisory -> {
                if (!policy.gate.authorize()) throw AuthorizationFailed()
                keystoreOp { use(create()) }
            }

            is ResolvedAndroidPolicy.Session ->
                try {
                    keystoreOp { use(create()) }
                } catch (_: HardwareKeyException.UserAuthenticationRequired) {
                    if (!policy.unlock()) throw AuthorizationFailed()
                    keystoreOp { use(create()) }
                }

            is ResolvedAndroidPolicy.PerUse -> {
                val crypto = keystoreOp { create() }
                if (!policy.prompt.authenticate(policy.method, wrap(crypto))) throw AuthorizationFailed()
                keystoreOp { use(crypto) }
            }
        }

    // --- keystore serialization ------------------------------------------------------------------

    /**
     * Runs a keystore [block] serialized (one in flight) and off the calling thread, normalizing any
     * keystore-originated failure to a [HardwareKeyException]. A [CryptoException] thrown *inside*
     * (e.g. the opaque [VerificationFailed] from [openInto], or [AuthorizationFailed]) passes through
     * untouched so a bad-tag open never leaks an oracle and is never relabeled a hardware failure.
     */
    private suspend fun <T> keystoreOp(block: () -> T): T =
        keystoreLock.withLock {
            withContext(keystoreDispatcher) {
                synchronized(keystoreMonitor) { mappingKeystoreFailures(block) }
            }
        }

    /**
     * [keystoreOp] for an ephemeral generation under the scratch [alias]: a caller cancelled while the key was made
     * gets the cancellation, and the key it will never receive, and so never close, is deleted. Best effort, like the
     * delete when a key is closed: one the keystore refuses leaves the entry under an alias nothing looks up.
     */
    internal suspend fun <T> ephemeralOp(
        alias: String,
        block: () -> T,
    ): T =
        keystoreLock.withLock {
            withContextReleasingOnCancel(
                keystoreDispatcher,
                release = { synchronized(keystoreMonitor) { discarded.discard(alias, Undeleted.Unconfirmed) } },
            ) { synchronized(keystoreMonitor) { mappingKeystoreFailures(block) } }
        }

    /**
     * [keystoreOp] for a store operation (a lookup, a load, a listing, a delete): a keystore failure is a
     * [com.ditchoom.buffer.crypto.KeyStoreException.StorageFailure], not a [HardwareKeyException].
     */
    private suspend fun <T> storeOp(block: () -> T): T = keystoreOp { mappingStoreFailures(block) }

    // --- keystore generation ---------------------------------------------------------------------

    private fun generateAesKey(
        alias: String,
        sizeBits: Int,
        policy: ResolvedAndroidPolicy,
    ): Placed<SecretKey> =
        generatePlaced(alias, ProtectedKeyAlgorithm.AesGcm, { it }) { request ->
            KeyGenerator
                .getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
                .apply {
                    init(aesSpec(alias, sizeBits, request, policy))
                }.generateKey()
        }

    private fun generateEcKeyPair(
        alias: String,
        policy: ResolvedAndroidPolicy,
    ): Placed<java.security.KeyPair> =
        generatePlaced(alias, ProtectedKeyAlgorithm.EcdsaP256, { it.private }) { request ->
            KeyPairGenerator
                .getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE)
                .apply {
                    initialize(ecSpec(alias, request, policy))
                }.generateKeyPair()
        }

    private fun generateAgreementKeyPair(
        alias: String,
        policy: ResolvedAndroidPolicy,
    ): Placed<java.security.KeyPair> =
        generatePlaced(alias, ProtectedKeyAlgorithm.EcdhP256, { it.private }) { request ->
            KeyPairGenerator
                .getInstance(KeyProperties.KEY_ALGORITHM_EC, ANDROID_KEY_STORE)
                .apply {
                    initialize(agreementSpec(alias, request, policy))
                }.generateKeyPair()
        }

    /** Generates under [alias], StrongBox first (see [generateWithStrongBoxFallback]), and confirms where it landed. */
    private inline fun <T> generatePlaced(
        alias: String,
        alg: ProtectedKeyAlgorithm,
        keyOf: (T) -> java.security.Key,
        build: (StrongBoxRequest) -> T,
    ): Placed<T> {
        val generated = generateWithStrongBoxFallback(build)
        var judged = false
        try {
            val verdict = custodyVerdict(placementOf(keyOf(generated.key)), KeyOrigin.JustGenerated(generated.attempt))
            judged = true
            return Placed(generated.key, confirmedPlacement(alias, alg, verdict))
        } finally {
            // A key whose placement could not even be read is not handed out, and not left behind under its alias.
            if (!judged) discarded.discard(alias, Undeleted.Unconfirmed)
        }
    }

    /**
     * Builds a key in StrongBox and, when [strongBoxRefusal] says so, in the TEE: a transient StrongBox refusal is
     * tried in StrongBox again up to [STRONGBOX_ATTEMPTS] times, every other refusal goes to the TEE at once. The TEE
     * key carries the reason and the keystore's code ([SecureElementFallback.ToWeakerSecureTier]); a TEE
     * failure is normalized to a [HardwareKeyException].
     */
    private inline fun <T> generateWithStrongBoxFallback(build: (StrongBoxRequest) -> T): Attempted<T> {
        var attempt = 1
        while (true) {
            val refusal =
                try {
                    return Attempted(build(StrongBoxRequest.StrongBox), StrongBoxAttempt.Accepted)
                } catch (e: GeneralSecurityException) {
                    e
                } catch (e: ProviderException) {
                    e
                }
            when (val decision = strongBoxRefusal(keystoreFailureFacts(refusal), attempt)) {
                StrongBoxRefusal.RetryStrongBox -> attempt++
                is StrongBoxRefusal.FallBackToTee ->
                    return mappingKeystoreFailures {
                        Attempted(build(StrongBoxRequest.Tee), StrongBoxAttempt.FellBack(decision.fallback))
                    }
            }
        }
    }

    /**
     * The placement of a key this call just generated under [alias], from [verdict] on its `KeyInfo`: the keystore's
     * own report, which only attestation verified off the device proves. A key outside secure hardware is deleted and
     * refused with [InsufficientKeyCustody]; when the keystore will not delete it, the refusal still stands, and the
     * provider deletes it before any later lookup of [alias] in this process rather than reattach it (see
     * [DiscardedKeys]).
     */
    private fun confirmedPlacement(
        alias: String,
        alg: ProtectedKeyAlgorithm,
        verdict: CustodyVerdict,
    ): KeyPlacement =
        when (verdict) {
            is CustodyVerdict.Accept -> verdict.placement
            is CustodyVerdict.DeleteAndRefuse -> {
                discarded.discard(alias, Undeleted.OutsideHardware(alg, verdict.offered))
                throw notHardware(alg, verdict.offered)
            }
        }

    /** A reattached key, wherever the keystore placed it: never deleted, and outside hardware it says so. */
    private fun reattachedPlacement(key: java.security.Key): KeyPlacement =
        when (val verdict = custodyVerdict(placementOf(key), KeyOrigin.Reattached)) {
            is CustodyVerdict.Accept -> verdict.placement
            is CustodyVerdict.DeleteAndRefuse -> error("a reattached key is never deleted")
        }

    private fun placementOf(key: java.security.Key): KeystorePlacement {
        val info = keyInfoOf(key)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            placementOfSecurityLevel(info.securityLevel)
        } else {
            @Suppress("DEPRECATION")
            placementOfLegacyKeyInfo(info.isInsideSecureHardware)
        }
    }
}

/** Which element a key generation asks for. */
internal sealed interface StrongBoxRequest {
    val strongBoxBacked: Boolean

    data object StrongBox : StrongBoxRequest {
        override val strongBoxBacked: Boolean get() = true
    }

    data object Tee : StrongBoxRequest {
        override val strongBoxBacked: Boolean get() = false
    }
}

/** A keystore generation's result, and how its StrongBox request went. */
private class Attempted<T>(
    val key: T,
    val attempt: StrongBoxAttempt,
)

/** Where a key lives, as its `KeyInfo` reports, and why it is not in StrongBox when it asked to be. */
internal data class KeyPlacement(
    val custody: KeyCustody.NonExportable,
    val fallback: SecureElementFallback,
)

/** What a get-or-generate found under an alias. */
internal sealed interface AliasEntry<out K> {
    class Attached<out K>(
        val key: K,
    ) : AliasEntry<K>

    class Generated<out K>(
        val key: K,
    ) : AliasEntry<K>

    /** The alias holds a key of [stored], not the one asked for. */
    class HoldsOther(
        val stored: ProtectedKeyAlgorithm,
    ) : AliasEntry<Nothing>
}

/** A generated keystore key with its [KeyPlacement]. */
internal class Placed<T>(
    val key: T,
    val placement: KeyPlacement,
)

internal fun newAlias(kind: String): String = "$ALIAS_PREFIX$kind-${UUID.randomUUID()}"

/** Rejects an AES key size a secure element does not back (only 128 / 256 bit). */
private fun requireValidAesSize(sizeBits: Int) {
    val valid =
        sizeBits == AES_128_KEY_BYTES * Byte.SIZE_BITS ||
            sizeBits == AES_256_KEY_BYTES * Byte.SIZE_BITS
    if (!valid) throw HardwareKeyException.UnsupportedHardwareKey()
}

// ANDROID_KEY_STORE / SECP256R1 are shared with the agreement helpers in
// HardwareKeyAgreement.android.kt (internal, not private); the SEC1/field-width constants stay
// private because same-named private constants already exist in other files of this package.
internal const val ANDROID_KEY_STORE = "AndroidKeyStore"
private val teeFloor = KeyCustody.NonExportable.Hardware(dedicatedSecureElement = false)

private const val AES_GCM_TRANSFORM = "AES/GCM/NoPadding"
private const val ECDSA_SHA256 = "SHA256withECDSA"
internal const val SECP256R1 = "secp256r1"
private const val ALIAS_PREFIX = "com.ditchoom.buffer.crypto.hw."
private const val P256_FIELD_BYTES = 32
private const val SEC1_UNCOMPRESSED = 0x04

// --- stateless keystore helpers (file-level: no provider state, kept off the class) --------------

private fun aesSpec(
    alias: String,
    sizeBits: Int,
    request: StrongBoxRequest,
    policy: ResolvedAndroidPolicy,
): KeyGenParameterSpec =
    KeyGenParameterSpec
        .Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        ).setKeySize(sizeBits)
        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
        // Randomized encryption stays *required* (the default): the keystore picks a fresh GCM IV
        // per seal, which the witness reads back and frames (see ProtectedAesGcmKey.gatedSeal). The
        // library never supplies a seal nonce — one reused GCM (key, nonce) pair is catastrophic.
        .setIsStrongBoxBacked(request.strongBoxBacked)
        .apply { applyUserAuth(policy) }
        .build()

internal fun ecSpec(
    alias: String,
    request: StrongBoxRequest,
    policy: ResolvedAndroidPolicy,
): KeyGenParameterSpec =
    KeyGenParameterSpec
        .Builder(alias, KeyProperties.PURPOSE_SIGN)
        .setAlgorithmParameterSpec(ECGenParameterSpec(SECP256R1))
        .setDigests(KeyProperties.DIGEST_SHA256)
        .setIsStrongBoxBacked(request.strongBoxBacked)
        .apply { applyUserAuth(policy) }
        .build()

/**
 * Runs [block], normalizing any keystore-originated failure to a [HardwareKeyException]. A
 * [CryptoException] thrown inside (the opaque [VerificationFailed] from [openInto], or
 * [AuthorizationFailed]) passes through untouched so a bad-tag open never leaks an oracle and is
 * never relabeled a hardware failure.
 */
private inline fun <T> mappingKeystoreFailures(block: () -> T): T =
    try {
        block()
    } catch (e: CryptoException) {
        throw e // VerificationFailed / AuthorizationFailed / already-mapped HardwareKeyException
    } catch (e: GeneralSecurityException) {
        throw mapKeystoreFailure(e)
    } catch (e: ProviderException) {
        throw mapKeystoreFailure(e)
    }

/**
 * Normalizes a keystore-originated failure to a sealed [HardwareKeyException] state. Walks the cause
 * chain because the JCA frequently wraps the real `android.security.KeyStoreException` inside a
 * [ProviderException]. Unrecognized failures collapse to [HardwareKeyException.UnsupportedHardwareKey]
 * (a public, non-secret outcome — never an oracle).
 */
private fun mapKeystoreFailure(failure: Throwable): HardwareKeyException {
    var cur: Throwable? = failure
    while (cur != null) {
        val mapped =
            when (cur) {
                is UserNotAuthenticatedException -> HardwareKeyException.UserAuthenticationRequired()
                is KeyPermanentlyInvalidatedException -> HardwareKeyException.KeyInvalidated()
                is StrongBoxUnavailableException -> HardwareKeyException.SecureElementUnavailable()
                is KeyStoreException ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && cur.isTransientFailure) {
                        HardwareKeyException.TransientHardwareFailure(retryable = true)
                    } else {
                        HardwareKeyException.UnsupportedHardwareKey()
                    }
                else -> null
            }
        if (mapped != null) return mapped
        cur = cur.cause
    }
    return HardwareKeyException.UnsupportedHardwareKey()
}

/** Encodes an EC public key as an uncompressed SEC1 point (`04 ‖ X ‖ Y`) for [VerifyKey]. */
private fun uncompressedPoint(pub: ECPublicKey): ReadBuffer {
    val field = P256_FIELD_BYTES
    val out = ByteArray(1 + 2 * field)
    out[0] = SEC1_UNCOMPRESSED.toByte()
    fixedBigEndian(pub.w.affineX, field).copyInto(out, 1)
    fixedBigEndian(pub.w.affineY, field).copyInto(out, 1 + field)
    return BufferFactory.Default.wrap(out)
}

/** A nonnegative [BigInteger] as exactly [n] big-endian bytes (left-padded / sign-byte stripped). */
private fun fixedBigEndian(
    value: BigInteger,
    n: Int,
): ByteArray {
    val be = value.toByteArray()
    return when {
        be.size == n -> be
        be.size == n + 1 && be[0].toInt() == 0 -> be.copyOfRange(1, be.size)
        be.size < n -> ByteArray(n - be.size) + be
        else -> be.copyOfRange(be.size - n, be.size)
    }
}

/**
 * The Android Keystore provider, resolved through a [SettlingLazy]. A device/emulator always
 * registers an `AndroidKeyStore` provider, but a host-JVM unit-test run — which inherits the common
 * test suite — has none, which is settled as [CapabilityFinding.Keystore.ProviderMissing] and keeps
 * [CryptoCapabilities.hardware] honestly [HardwareSupport.Unavailable] off-device. A registered
 * provider whose keystore fails to load is [CapabilityFinding.Keystore.LoadFailed] for the retry window
 * only, instead of pinning the failure for the process lifetime.
 */
private val androidResolution =
    SettlingLazy<ProtectedKeyResolution>(PROBE_RETRY_AFTER, TimeSource.Monotonic) {
        if (!androidKeystoreProviderRegistered()) {
            Settlement.Settled(keystoreRefused(CapabilityFinding.Keystore.ProviderMissing))
        } else {
            try {
                Settlement.Settled(
                    ProtectedKeyResolution.Available(
                        ProtectedKeyBackend.AndroidKeystore,
                        AndroidKeystoreHardwareKeyProvider(
                            KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) },
                            Dispatchers.Default,
                        ),
                    ),
                )
            } catch (_: GeneralSecurityException) {
                keystoreLoadFailed()
            } catch (_: java.io.IOException) {
                keystoreLoadFailed()
            } catch (_: ProviderException) {
                keystoreLoadFailed()
            } catch (
                @Suppress("TooGenericExceptionCaught") _: RuntimeException,
            ) {
                // A provider that is registered but whose keystore throws an unchecked failure while loading: still a
                // load failure for this attempt, never a crash of the resolution and never a weaker store.
                keystoreLoadFailed()
            }
        }
    }

private fun keystoreLoadFailed(): Settlement<ProtectedKeyResolution> =
    Settlement.Unsettled(keystoreRefused(CapabilityFinding.Keystore.LoadFailed))

internal actual fun platformProtectedKeyResolution(): ProtectedKeyResolution = androidResolution.get()
