@file:OptIn(ExperimentalForeignApi::class)
@file:Suppress("MatchingDeclarationName") // MPP platform-suffixed helper file

package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_AUTH
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_INPUT
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_LOCKED
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_PEER
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_OK
import com.ditchoom.buffer.crypto.cinterop.cryptokit.bcks_secure_enclave_p256_ka_agree_ctx
import com.ditchoom.buffer.crypto.cinterop.cryptokit.bcks_secure_enclave_p256_ka_generate
import com.ditchoom.buffer.crypto.cinterop.cryptokit.bcks_secure_enclave_p256_ka_generate_ac
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.posix.size_tVar
import kotlin.coroutines.cancellation.CancellationException

/*
 * Secure Enclave ECDH P-256 key agreement, plus the durable record framing both Enclave key kinds
 * share. Split from HardwareKeys.apple.kt, which retains the provider, the signing path, and the
 * shared generate plumbing.
 *
 * The custody model is the signing path's: the Enclave holds the private scalar and runs the
 * Diffie-Hellman *inside* the element ([bcks_secure_enclave_p256_ka_agree]); only the raw shared
 * secret crosses back, into a wiped [SecureBuffer] the common [validateRawSecret] / HKDF seam
 * consumes. So `keyAgreement()` / `hpke()` compose with an Enclave key unchanged, and the scalar
 * never enters process memory.
 *
 * Agreement keys are **advisory**-gated only. CryptoKit would accept a `SecAccessControl` on an
 * Enclave agreement key, but [UserAuthenticatedKeyProvider] exposes no key-agreement surface — an
 * OS-bound agreement key would have no caller and no test — so the gate here is the advisory
 * [ProtectedKeySpec.authorization], evaluated before every derive.
 */

/** Generates an advisory-gated P-256 key-agreement key inside the Secure Enclave (blob + point). */
internal fun enclaveGenerateKaP256(): EnclaveP256Key =
    enclaveGenerate { blobPtr, blobCap, blobLen, pointPtr, pointCap, pointLen ->
        bcks_secure_enclave_p256_ka_generate(blobPtr, blobCap, blobLen, pointPtr, pointCap, pointLen)
    }

/**
 * Generates an **access-controlled** P-256 key-agreement key inside the Secure Enclave — the element
 * itself refuses a derive without a satisfied [SecAccessControl] authentication ([method]: userPresence
 * or biometryCurrentSet). Used for [UserAuthenticationPolicy] agreement keys; the returned blob
 * restores only under an authenticated LAContext (see [enclaveAgreeP256]).
 */
internal fun enclaveGenerateKaP256AccessControlled(method: UserAuthenticationMethod): EnclaveP256Key =
    enclaveGenerate { blobPtr, blobCap, blobLen, pointPtr, pointCap, pointLen ->
        // The shim's authReq selector matches laMethod(): 1 = userPresence, 2 = biometryCurrentSet.
        bcks_secure_enclave_p256_ka_generate_ac(
            method.laMethod(),
            blobPtr,
            blobCap,
            blobLen,
            pointPtr,
            pointCap,
            pointLen,
        )
    }

/**
 * Runs `DH(enclaveKey, peer)` inside the Enclave — the key restored from [blob], authorized through
 * the LAContext behind [laHandle] (`0` = none), the peer supplied as its uncompressed SEC1 point —
 * and returns the raw 32-byte shared secret in a wiped [SecureBuffer] (the common seam applies the
 * KDF / validation above it).
 *
 * A rejected peer point (malformed, wrong length, off-curve) surfaces as the uniform
 * [InvalidPublicKey] with the shim's cause dropped — the same no-oracle contract as the software
 * agreement glue. Returns `null` when the OS denied user authentication (the caller maps it to the
 * policy-appropriate typed exception). A blob this Enclave can no longer restore is
 * [HardwareKeyException.KeyInvalidated].
 */
internal fun enclaveAgreeP256(
    blob: ReadBuffer,
    peerPoint: ReadBuffer,
    laHandle: Long = 0L,
): PlatformBuffer? {
    val cap = KeyAgreementCurve.P256.sharedSecretBytes
    val out = secureScratch.allocate(cap)
    var status = -1
    var written = 0
    memScoped {
        val secretLen = alloc<size_tVar>()
        val peerLen = peerPoint.remaining()
        blob.withRemainingBytes { blobPtr, blobLen ->
            peerPoint.withRemainingBytes2(peerLen) { peerPtr ->
                out.withWritablePointer(cap) { secretPtr ->
                    status =
                        bcks_secure_enclave_p256_ka_agree_ctx(
                            blobPtr.reinterpret(),
                            blobLen.convert(),
                            laHandle,
                            peerPtr.reinterpret(),
                            peerLen.convert(),
                            secretPtr.reinterpret(),
                            cap.convert(),
                            secretLen.ptr,
                        )
                }
            }
        }
        written = secretLen.value.toInt()
    }
    if (status == BCKS_OK) {
        out.position(written)
        out.resetForRead()
        return out
    }
    out.freeNativeMemory()
    // A denied user authentication is `null`, not a throw: the gated closure decides the typed
    // outcome (session re-prompt vs terminal), exactly as the signing path does.
    if (status == BCKS_ERR_AUTH) return null
    throw enclaveAgreeFailure(status)
}

/**
 * The typed failure a non-OK, non-auth agreement status stands for. Returned rather than thrown so
 * the caller frees the secret buffer first and keeps a single throw site.
 */
internal fun enclaveAgreeFailure(status: Int): Throwable =
    when (status) {
        // Every peer-point rejection — malformed encoding, wrong length, off-curve — arrives as this
        // one code, so the exception carries no information about *which* check failed.
        BCKS_ERR_PEER -> InvalidPublicKey(KeyAgreementCurve.P256)
        // The Enclave cannot restore this blob (wrong device, or an OS-invalidated key).
        BCKS_ERR_INPUT -> HardwareKeyException.KeyInvalidated()
        // The key's protection class is unavailable while the device is locked; it works again after the unlock.
        BCKS_ERR_LOCKED -> HardwareKeyException.DeviceLocked()
        else -> HardwareKeyException.TransientHardwareFailure(retryable = false)
    }

/**
 * Probes the Enclave's ECDH support end to end: generate a throwaway advisory agreement key, then
 * run one real agreement against a freshly generated software peer through the production
 * [enclaveAgreeP256] path. Generation alone would over-promise: an element that mints the key
 * and then refuses the DH must not report hardware custody.
 */
internal fun probeEnclaveAgreement(): Settlement<AgreementSupport> =
    enclaveAgreementOutcome {
        val key = enclaveGenerateKaP256()
        try {
            val peer = generateKeyPairPlatform(KeyAgreementCurve.P256)
            try {
                // A refused authentication on a key bound to none says nothing about agreement.
                val secret =
                    enclaveAgreeP256(key.blob, peer.publicKey.encoded, laHandle = 0L)
                        ?: throw HardwareKeyException.UserAuthenticationRequired()
                val agreed = secret.remaining() == KeyAgreementCurve.P256.sharedSecretBytes
                secret.freeNativeMemory()
                if (agreed) AgreementSupport.Supported else AgreementSupport.NotSupported
            } finally {
                peer.close()
            }
        } finally {
            key.blob.freeNativeMemory()
            key.point.freeNativeMemory()
        }
    }

/**
 * How one agreement [probe] that answered, or failed, is held. A binary that may not use the Enclave, and an element
 * that ran the agreement and declined a valid peer, have answered: agreement is settled off. A locked device is not
 * held at all, so the call after the unlock probes again. Any other failure says nothing about the element and is
 * asked again after the probe window, but not for ever: after [UNDECIDED_PROBES] windows that ended undecided the
 * element has answered as clearly as it will, so a device whose agreement always fails does not mint and discard a key
 * every few seconds for the process life. Cancellation and errors pass through.
 */
internal inline fun enclaveAgreementOutcome(probe: () -> AgreementSupport): Settlement<AgreementSupport> =
    try {
        Settlement.Settled(probe())
    } catch (e: CancellationException) {
        throw e
    } catch (_: HardwareKeyException.AccessDenied) {
        Settlement.Settled(AgreementSupport.NotSupported)
    } catch (_: InvalidPublicKey) {
        Settlement.Settled(AgreementSupport.NotSupported)
    } catch (_: HardwareKeyException.DeviceLocked) {
        Settlement.ThisCallOnly(AgreementSupport.DeviceLocked)
    } catch (
        @Suppress("TooGenericExceptionCaught") _: Exception,
    ) {
        Settlement.Undecided(AgreementSupport.Undecided, settlesAs = AgreementSupport.NotSupported)
    }

// =============================================================================
// Durable Enclave key record — `u8 kind | u16 pointLen | point | blob`
// =============================================================================
//
// The public point and the Enclave restore blob together fully describe a persistent key (the point
// builds the VerifyKey / KeyAgreementPublicKey; the blob reconstructs the key inside the Enclave).
// They are framed into one opaque buffer the store persists verbatim in a Keychain item.
//
// The leading kind byte is what keeps signing and agreement keys from loading as each other: both
// are (point, blob) pairs, structurally indistinguishable without it. Records written before the
// agreement kind existed carry no kind byte and begin with the point length's high byte, which is
// always 0x00 for a 65-byte point — so a leading 0x00 identifies a legacy signing record and is
// parsed under the old layout.

/** The two persistent Enclave key kinds, tagged in the durable record's first byte. */
internal enum class EnclaveKeyKind(
    val tag: Int,
) {
    Signing(1),
    Agreement(2),
}

/** A parsed durable record: the key [kind] plus freshly-owned restore [blob] and public [point]. */
internal class EnclaveRecord(
    val kind: EnclaveKeyKind,
    val blob: PlatformBuffer,
    val point: PlatformBuffer,
)

/** Frames [kind] + [point] + [blob] into a durable record, without disturbing either source's position. */
internal fun frameEnclaveRecord(
    kind: EnclaveKeyKind,
    point: ReadBuffer,
    blob: ReadBuffer,
): PlatformBuffer {
    val pointLen = point.remaining()
    val out = BufferFactory.Default.allocate(RECORD_HEADER_BYTES + pointLen + blob.remaining())
    out.writeByte(kind.tag.toByte())
    out.writeShort(pointLen.toShort())
    appendPreservingPosition(out, point)
    appendPreservingPosition(out, blob)
    out.resetForRead()
    return out
}

/** Splits a durable record into its kind and freshly-owned (blob, point) buffers. */
internal fun parseEnclaveRecord(record: ReadBuffer): EnclaveRecord {
    if (record.remaining() < RECORD_HEADER_BYTES) throw KeyStoreException.CorruptEntry()
    val first = record.readByte().toInt() and BYTE_MASK
    val legacy = first == LEGACY_SIGNING_TAG
    // Legacy: `first` was the point length's high byte (0x00), so its low byte comes next.
    val pointLen =
        if (legacy) record.readByte().toInt() and BYTE_MASK else record.readShort().toInt() and SHORT_MASK
    if (pointLen > record.remaining()) throw KeyStoreException.CorruptEntry()
    val point = copyBuffer(record.readBytes(pointLen), BufferFactory.Default)
    val blob = copyBuffer(record.readBytes(record.remaining()), BufferFactory.Default)
    return EnclaveRecord(if (legacy) EnclaveKeyKind.Signing else enclaveKind(first), blob, point)
}

/**
 * The [ProtectedKeyAlgorithm] a stored record holds, read without consuming it — the store's
 * kind check before it hands the record to the matching re-attach path (a mismatch answers `null`
 * on a load and [KeyStoreException.AliasMismatch] on a get-or-generate).
 */
internal fun enclaveRecordAlgorithm(record: ReadBuffer): ProtectedKeyAlgorithm {
    if (record.remaining() == 0) throw KeyStoreException.CorruptEntry()
    return when (record.get(record.position()).toInt() and BYTE_MASK) {
        LEGACY_SIGNING_TAG, EnclaveKeyKind.Signing.tag -> ProtectedKeyAlgorithm.EcdsaP256
        EnclaveKeyKind.Agreement.tag -> ProtectedKeyAlgorithm.EcdhP256
        else -> throw KeyStoreException.CorruptEntry()
    }
}

private fun enclaveKind(tag: Int): EnclaveKeyKind =
    when (tag) {
        EnclaveKeyKind.Signing.tag -> EnclaveKeyKind.Signing
        EnclaveKeyKind.Agreement.tag -> EnclaveKeyKind.Agreement
        else -> throw KeyStoreException.CorruptEntry()
    }

/** Appends [src]'s remaining bytes to [dst] without touching [src] (it may be a live key buffer shared by threads). */
private fun appendPreservingPosition(
    dst: PlatformBuffer,
    src: ReadBuffer,
) {
    copyInto(src, dst)
}

private const val RECORD_HEADER_BYTES = 1 + 2 // kind byte + u16 point length
private const val LEGACY_SIGNING_TAG = 0x00
private const val BYTE_MASK = 0xFF
private const val SHORT_MASK = 0xFFFF
