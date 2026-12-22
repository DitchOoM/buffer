package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.fromHexString
import com.ditchoom.buffer.toHexString

/**
 * js/wasmJs key agreement. In a browser it runs over **WebCrypto** (`crypto.subtle`), whose
 * key-agreement API is entirely Promise-based, so the witness is async-only. Under Node the witness
 * is Blocking, through `node:crypto` (see NodeCrypto.jsAndWasmJs.kt), and the `…Async` variants
 * keep using WebCrypto (the cross-check the tests compare the blocking path against).
 *
 * X25519 in WebCrypto landed only in newer engines (Chrome 137+, Firefox 129+, Safari 17+, Node
 * stable). It is **feature-detected** at runtime via [webCryptoSupportsX25519]; if the engine lacks
 * it the async X25519 entry points throw [UnsupportedOperationException] (the documented error path
 * for an absent algorithm) rather than silently degrading. ECDH P-256/384/521 is broadly available.
 *
 * Encoding matches the pinned cross-platform contract: public keys are the raw 32-byte X25519
 * u-coordinate and the uncompressed `0x04 ‖ X ‖ Y` EC point, and **private keys are the raw
 * big-endian scalar** (32/48/66 bytes) — the same bytes the JVM/Apple/Linux glue produce, so
 * [KeyAgreementPrivateKey.exportEncoded] / [importPrivateKey] are byte-portable. WebCrypto imports
 * private keys as PKCS#8, so the stored scalar is wrapped via [scalarToPkcs8Hex] just before the
 * derive call. Off-curve / low-order peer points are rejected by `importKey` / `deriveBits`,
 * surfaced as [InvalidPublicKey].
 *
 * ZEROIZATION LIMITATION (documented, accepted): private scalars and derived shared secrets cross
 * the Kotlin↔WebCrypto boundary as immutable hex Strings ([scalarToPkcs8Hex], the `privateHex` /
 * shared-secret results), which cannot be wiped — the copies live on the GC heap until collected.
 * WebCrypto also copies imported key bytes into engine-internal state Kotlin cannot reach, so
 * Int8Array marshalling would narrow but not close the exposure. In-memory secrecy on the web
 * targets is best-effort; SecureBuffer wiping covers only the Kotlin-side buffers.
 */

private const val NIBBLE_BITS = 4

// --- raw scalar -> PKCS#8 (WebCrypto importKey('pkcs8') input) ----------------
// The KA private encoding is the raw big-endian scalar (cross-platform). WebCrypto imports PKCS#8,
// so the scalar is wrapped here just before the exchange. X25519 is the fixed RFC 8410 prefix; the
// NIST curves wrap an RFC 5915 ECPrivateKey in PKCS#8 with a tiny DER writer.

private const val DER_SHORT_LEN_LIMIT = 0x80
private const val DER_ONE_BYTE_LIMIT = 0x100
private const val LEN_BYTE_SHIFT = 8
private const val LEN_BYTE_MASK = 0xFF

/** RFC 8410 PKCS#8 prefix for an X25519 private key: SEQUENCE wrapping id-X25519 + 32-byte scalar. */
private const val X25519_PKCS8_PREFIX = "302e020100300506032b656e04220420"

private fun hx2(v: Int): String {
    val d = "0123456789abcdef"
    return "" + d[(v ushr NIBBLE_BITS) and 0xF] + d[v and 0xF]
}

private fun derLen(len: Int): String =
    when {
        len < DER_SHORT_LEN_LIMIT -> hx2(len)
        len < DER_ONE_BYTE_LIMIT -> "81" + hx2(len)
        else -> "82" + hx2(len ushr LEN_BYTE_SHIFT) + hx2(len and LEN_BYTE_MASK)
    }

private fun tlv(
    tag: String,
    value: String,
): String = tag + derLen(value.length / 2) + value

private fun ecCurveOidHex(curve: KeyAgreementCurve): String =
    when (curve) {
        KeyAgreementCurve.P256 -> "2a8648ce3d030107" // 1.2.840.10045.3.1.7
        KeyAgreementCurve.P384 -> "2b81040022" // 1.3.132.0.34
        KeyAgreementCurve.P521 -> "2b81040023" // 1.3.132.0.35
        KeyAgreementCurve.X25519 -> error("X25519 uses the RFC 8410 wrapper")
    }

/** Wraps the raw private [scalar] for [curve] in the PKCS#8 DER WebCrypto's `importKey('pkcs8')` accepts. */
internal fun scalarToPkcs8Hex(
    curve: KeyAgreementCurve,
    scalar: ReadBuffer,
): String {
    val dHex = scalar.toHexString()
    if (curve == KeyAgreementCurve.X25519) return X25519_PKCS8_PREFIX + dHex
    // ECPrivateKey ::= SEQUENCE { version INTEGER(1), privateKey OCTET STRING(scalar) }
    val ecPrivateKey = tlv("30", tlv("02", "01") + tlv("04", dHex))
    // AlgorithmIdentifier ::= SEQUENCE { id-ecPublicKey, namedCurve OID }
    val algId = tlv("30", tlv("06", "2a8648ce3d0201") + tlv("06", ecCurveOidHex(curve)))
    // PrivateKeyInfo ::= SEQUENCE { version INTEGER(0), AlgorithmIdentifier, OCTET STRING(ECPrivateKey) }
    return tlv("30", tlv("02", "00") + algId + tlv("04", ecPrivateKey))
}

/**
 * Under Node every curve is [KeyAgreementSupport.Blocking] (`createECDH` for the P-curves,
 * `crypto.diffieHellman` for X25519; see NodeCrypto.jsAndWasmJs.kt); in a browser it stays async-only.
 */
actual fun CryptoCapabilities.keyAgreement(curve: KeyAgreementCurve): KeyAgreementSupport =
    if (nodeCryptoAvailable()) {
        KeyAgreementSupport.Blocking(KeyAgreementBlockingOpsImpl(curve))
    } else {
        KeyAgreementSupport.AsyncOnly(KeyAgreementAsyncOpsImpl(curve))
    }

private fun nodeId(curve: KeyAgreementCurve): Int =
    when (curve) {
        KeyAgreementCurve.X25519 -> 0
        KeyAgreementCurve.P256 -> 1
        KeyAgreementCurve.P384 -> 2
        KeyAgreementCurve.P521 -> 3
    }

internal actual fun generateKeyPairPlatform(curve: KeyAgreementCurve): KeyAgreementKeyPair {
    val pair =
        nodeCrypto(NODE_OP_GENERATE_KEY_AGREEMENT_KEY, nodeId(curve)) ?: throw IllegalStateException("node:crypto refused key generation")
    try {
        val scalarBytes = curve.privateKeyBytes.inWholeBytes.toInt()
        val publicKey = KeyAgreementPublicKey.of(curve, pair.toReadBuffer(BufferFactory.Default, scalarBytes, pair.size - scalarBytes))
        val privBuf = pair.toReadBuffer(secureScratch, 0, scalarBytes)
        return keyAgreementKeyPairOf(curve, keyAgreementPrivateKeyOf(curve, privBuf), publicKey)
    } finally {
        pair.release()
    }
}

/**
 * The raw secret from node, in a wiped scratch buffer. Node rejects an off-curve / malformed peer point (ECDH) and a
 * low-order X25519 point (OpenSSL refuses the all-zero output); both come back as `null` and become the same
 * [InvalidPublicKey] every platform raises, with no engine message to tell the cases apart.
 */
private fun nodeRawSecret(
    privateKey: KeyAgreementPrivateKey,
    peerPublicKey: KeyAgreementPublicKey,
): PlatformBuffer {
    val curve = privateKey.curve
    require(curve == peerPublicKey.curve) { "private/public key curve mismatch" }
    val raw =
        privateKey.requireInMemoryMaterial().withNodeBytes { k ->
            peerPublicKey.encoded.withNodeBytes { p -> nodeCrypto(NODE_OP_DERIVE_SECRET, nodeId(curve), k, p) }
        } ?: throw InvalidPublicKey(curve)
    try {
        return raw.toReadBuffer(secureScratch)
    } finally {
        raw.release()
    }
}

internal actual fun deriveSharedSecretPlatform(
    privateKey: KeyAgreementPrivateKey,
    peerPublicKey: KeyAgreementPublicKey,
    info: ReadBuffer?,
    length: Int,
    salt: ReadBuffer?,
    factory: BufferFactory,
): ReadBuffer = deriveFromRawSecret(privateKey.curve, nodeRawSecret(privateKey, peerPublicKey), info, length, salt, factory)

/** WebCrypto algorithm descriptor for a curve, e.g. `"X25519"` or named-curve EC. */
private fun ensureSupported(curve: KeyAgreementCurve) {
    if (curve == KeyAgreementCurve.X25519 && !webCryptoSupportsX25519) {
        throw UnsupportedOperationException("X25519 is not available in this WebCrypto engine")
    }
}

internal actual suspend fun generateKeyPairAsyncPlatform(curve: KeyAgreementCurve): KeyAgreementKeyPair {
    ensureSupported(curve)
    // WebCrypto returns "publicHex|privateHex" (raw public export, raw private scalar from JWK `d`), or
    // the sentinel "UNSUPPORTED" if the engine lacks the algorithm (e.g. X25519 on an older browser).
    val result = webCryptoGenerateKeyPair(curve.curveName)
    if (result.publicHex == UNSUPPORTED_SENTINEL) {
        throw UnsupportedOperationException("${curve.curveName} is not available in this WebCrypto engine")
    }
    val pubBuf = BufferFactory.Default.fromHexString(result.publicHex)
    val privBuf = secureScratch.fromHexString(result.privateHex)
    val publicKey = KeyAgreementPublicKey.of(curve, pubBuf)
    return keyAgreementKeyPairOf(curve, keyAgreementPrivateKeyOf(curve, privBuf), publicKey)
}

// A failed WebCrypto import/deriveBits is mapped to a single uniform InvalidPublicKey: Throwable is
// caught and its cause intentionally dropped so a malformed/off-curve peer point cannot be told apart
// by the engine's exception type (oracle avoidance).
@Suppress("SwallowedException", "TooGenericExceptionCaught")
internal actual suspend fun deriveSharedSecretAsyncPlatform(
    privateKey: KeyAgreementPrivateKey,
    peerPublicKey: KeyAgreementPublicKey,
    info: ReadBuffer?,
    length: Int,
    salt: ReadBuffer?,
    factory: BufferFactory,
): ReadBuffer {
    val curve = privateKey.curve
    require(curve == peerPublicKey.curve) { "private/public key curve mismatch" }
    ensureSupported(curve)

    val sharedHex =
        try {
            webCryptoDeriveSharedSecret(
                curve.curveName,
                scalarToPkcs8Hex(curve, privateKey.requireInMemoryMaterial()),
                peerPublicKey.encoded.toHexString(),
            )
        } catch (e: Throwable) {
            // A failed import / deriveBits means an off-curve / low-order / malformed peer point.
            throw InvalidPublicKey(curve)
        }
    if (sharedHex == UNSUPPORTED_SENTINEL) {
        throw UnsupportedOperationException("${curve.curveName} is not available in this WebCrypto engine")
    }
    val raw = secureScratch.fromHexString(sharedHex)
    return deriveFromRawSecret(curve, raw, info, length, salt, factory)
}

/**
 * Raw DH secret seam for HPKE/DHKEM on the web. Awaits WebCrypto `deriveBits` and returns the raw
 * secret in a wiped SecureBuffer (no KDF). Same validation contract as [deriveSharedSecretAsync].
 */
@Suppress("SwallowedException", "TooGenericExceptionCaught")
internal actual suspend fun dhRawSecretInMemory(
    privateKey: KeyAgreementPrivateKey,
    peerPublicKey: KeyAgreementPublicKey,
): PlatformBuffer {
    // Under Node the secret comes from node:crypto synchronously, so this suspend function returns
    // without ever suspending: a caller that cannot block (no runBlocking on js) can drive it with
    // `startCoroutineUninterceptedOrReturn` and get the value directly.
    if (nodeCryptoAvailable()) {
        return validateRawSecret(privateKey.curve, nodeRawSecret(privateKey, peerPublicKey))
    }
    val curve = privateKey.curve
    require(curve == peerPublicKey.curve) { "private/public key curve mismatch" }
    ensureSupported(curve)

    val sharedHex =
        try {
            webCryptoDeriveSharedSecret(
                curve.curveName,
                scalarToPkcs8Hex(curve, privateKey.requireInMemoryMaterial()),
                peerPublicKey.encoded.toHexString(),
            )
        } catch (e: Throwable) {
            throw InvalidPublicKey(curve)
        }
    if (sharedHex == UNSUPPORTED_SENTINEL) {
        throw UnsupportedOperationException("${curve.curveName} is not available in this WebCrypto engine")
    }
    val raw = secureScratch.fromHexString(sharedHex)
    return validateRawSecret(curve, raw)
}

/** Sentinel the JS/wasm glue returns when WebCrypto lacks the requested algorithm (e.g. X25519). */
internal const val UNSUPPORTED_SENTINEL: String = "UNSUPPORTED"

/** Result of a WebCrypto key-pair generation, marshalled as hex (raw public, raw/PKCS#8 private). */
internal class WebCryptoKeyPair(
    val publicHex: String,
    val privateHex: String,
)

/** Runtime feature-detect: does this WebCrypto engine implement X25519 key agreement? */
internal expect val webCryptoSupportsX25519: Boolean

/** Generates a [curveName] key pair via WebCrypto, returning raw-encoded keys as hex. */
internal expect suspend fun webCryptoGenerateKeyPair(curveName: String): WebCryptoKeyPair

/** Computes the raw ECDH/X25519 shared secret via WebCrypto, returning it as hex. */
internal expect suspend fun webCryptoDeriveSharedSecret(
    curveName: String,
    privateHex: String,
    peerPublicHex: String,
): String
