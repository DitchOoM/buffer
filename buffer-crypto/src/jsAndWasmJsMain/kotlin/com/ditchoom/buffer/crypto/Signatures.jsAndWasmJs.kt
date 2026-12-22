package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.fromHexString
import com.ditchoom.buffer.toHexString

/**
 * js/wasmJs signature support.
 *
 * WebCrypto's `SubtleCrypto.sign` / `.verify` are **async-only**, so in a browser every scheme's
 * witness is [SignatureSupport.AsyncOnly] — the synchronous ops are not members of it and cannot be
 * reached. Under Node the witness is [SignatureSupport.Blocking] for all four schemes, through
 * `node:crypto` (`crypto.sign` / `crypto.verify`, `dsaEncoding: 'ieee-p1363'`); see
 * NodeCrypto.jsAndWasmJs.kt for how the module is loaded and what zeroing means there.
 * The async witness ops call WebCrypto through a per-engine bridge
 * (`dynamic` on JS, `@JsFun` externals on wasmJs).
 *
 * ECDSA signatures on WebCrypto are **raw P1363** (`r ‖ s`, fixed-width), pinned by
 * [ecdsaSignatureEncoding]; the Wycheproof suite exercises the `..._p1363_test.json` files here.
 *
 * Ed25519 is only present on newer engines (Chrome 137+/Firefox 129+/Safari 17+, Node stable). We
 * **feature-detect** it (see [webCryptoEd25519Available]); when absent every Ed25519 op throws
 * [UnsupportedOperationException], matching the capability contract.
 *
 * ZEROIZATION LIMITATION (documented, accepted): private key material crosses the
 * Kotlin↔WebCrypto boundary as immutable hex Strings (the PKCS#8 wrappers below), which cannot
 * be wiped — the copies live on the GC heap until collected. WebCrypto also copies imported key
 * bytes into engine-internal state Kotlin cannot reach, so Int8Array marshalling would narrow but
 * not close the exposure. In-memory secrecy on the web targets is best-effort; SecureBuffer
 * wiping covers only the Kotlin-side buffers.
 */

actual val ecdsaSignatureEncoding: EcdsaSignatureEncoding get() = EcdsaSignatureEncoding.P1363

/**
 * WebCrypto's sign/verify are `suspend`-only, so every scheme is [SignatureSupport.AsyncOnly] — the
 * synchronous ops are not reachable. Ed25519's actual engine support is feature-detected at call
 * time (see [ed25519AsyncAvailable]); the async ops throw [UnsupportedOperationException] if absent.
 */
actual fun CryptoCapabilities.signatures(scheme: SignatureScheme): SignatureSupport =
    if (nodeCryptoAvailable()) {
        // Node: synchronous node:crypto for every scheme (see NodeCrypto.jsAndWasmJs.kt).
        SignatureSupport.Blocking(SignatureBlockingOpsImpl(scheme))
    } else {
        SignatureSupport.AsyncOnly(SignatureAsyncOpsImpl(scheme))
    }

// Node scheme number in the bridge: 0 Ed25519, 1 P-256, 2 P-384, 3 P-521.
private fun nodeId(scheme: SignatureScheme): Int =
    when (scheme) {
        SignatureScheme.Ed25519 -> 0
        SignatureScheme.EcdsaP256 -> 1
        SignatureScheme.EcdsaP384 -> 2
        SignatureScheme.EcdsaP521 -> 3
    }

private fun nodeScalarBytes(scheme: SignatureScheme): Int =
    when (scheme) {
        SignatureScheme.Ed25519 -> ED25519_SEED_BYTES
        SignatureScheme.EcdsaP256 -> P256_SCALAR_BYTES
        SignatureScheme.EcdsaP384 -> P384_SCALAR_BYTES
        SignatureScheme.EcdsaP521 -> P521_SCALAR_BYTES
    }

/** `crypto.sign` over a KeyObject node builds from the raw scalar; ECDSA is IEEE P1363 `r || s`. */
internal actual fun signIntoPlatform(
    key: SigningKey,
    message: ReadBuffer,
    dest: WriteBuffer,
): Int {
    val signature =
        key.requireInMemoryMaterial().withNodeBytes { k ->
            message.withNodeBytes { m -> nodeCrypto(NODE_OP_SIGN, nodeId(key.scheme), k, m) }
        } ?: throw IllegalStateException("node:crypto refused to sign")
    try {
        val size = signature.size
        require(dest.remaining() >= size) { "dest needs $size bytes remaining, has ${dest.remaining()}" }
        signature.writeTo(dest)
        return size
    } finally {
        signature.release()
    }
}

/** Generates through node (`createECDH` for the P-curves, `generateKeyPairSync` for Ed25519). */
internal actual fun generateSigningKeyPlatform(
    scheme: SignatureScheme,
    factory: BufferFactory,
): SyncCapableSigningKey {
    val pair = nodeCrypto(NODE_OP_GENERATE_SIGNING_KEY, nodeId(scheme)) ?: throw IllegalStateException("node:crypto refused key generation")
    val scalarBytes = nodeScalarBytes(scheme)
    try {
        val verifyKey = verifyKeyOf(scheme, pair.toReadBuffer(BufferFactory.Default, scalarBytes, pair.size - scalarBytes))
        val privBuf = pair.toReadBuffer(secureScratch, 0, scalarBytes)
        return try {
            signingKeyOf(scheme, privBuf, verifyKey, factory)
        } finally {
            privBuf.freeNativeMemory()
        }
    } finally {
        pair.release()
    }
}

/** A malformed key or signature is a failed verification, as on the other platforms. */
internal actual fun verifyPlatform(
    key: VerifyKey,
    message: ReadBuffer,
    signature: ReadBuffer,
): Boolean {
    // The bridge answers a one-byte array for a valid signature and null for everything else.
    return key.requireInMemoryMaterial().withNodeBytes { k ->
            message.withNodeBytes { m ->
                signature.withNodeBytes { s -> nodeCrypto(NODE_OP_VERIFY, nodeId(key.scheme), k, m, s) }
            }
        } != null
}

// ---------------------------------------------------------------------------
// Per-engine WebCrypto bridge (dynamic on JS, @JsFun on wasmJs).
// All material crosses the boundary as hex strings to dodge typed-array marshalling
// differences between the two backends — crypto inputs are small (keys/sigs/short msgs).
// ---------------------------------------------------------------------------

/** Feature-detect Ed25519 by attempting a key import; cached. `false` ⇒ Ed25519 unsupported. */
internal expect suspend fun webCryptoEd25519Available(): Boolean

/** WebCrypto sign. [privateMaterialHex] is PKCS#8 DER hex; returns the signature hex. */
internal expect suspend fun webCryptoSign(
    scheme: SignatureScheme,
    privateMaterialHex: String,
    messageHex: String,
): String

/** WebCrypto verify. [publicMaterialHex] is the raw/SPKI public key hex per scheme. */
internal expect suspend fun webCryptoVerify(
    scheme: SignatureScheme,
    publicMaterialHex: String,
    messageHex: String,
    signatureHex: String,
): Boolean

/**
 * WebCrypto key generation for [scheme]. Returns `"<privHex>:<pubHex>"` — the raw private material
 * (Ed25519 32-byte seed / ECDSA big-endian scalar) and the raw public key (Ed25519 32-byte point /
 * ECDSA uncompressed SEC1 point), both lowercase hex. Throws (engine rejection) for an unsupported
 * scheme (e.g. Ed25519 where the engine lacks it).
 */
internal expect suspend fun webCryptoGenerateKeyPair(scheme: SignatureScheme): String

// ---------------------------------------------------------------------------
// Hex marshalling uses the buffer primitives (ReadBuffer.toHexString /
// BufferFactory.fromHexString) — no ByteArray staging beyond the WebCrypto string boundary.
// ---------------------------------------------------------------------------

private const val HEX = "0123456789abcdef"
private const val NIBBLE_BITS = 4
private const val NIBBLE_MASK = 0xF
private const val BYTE_MASK = 0xFF
private const val BYTE_BITS = 8

// EC private-scalar / coordinate widths (bytes) per curve.
private const val P256_SCALAR_BYTES = 32
private const val P384_SCALAR_BYTES = 48
private const val P521_SCALAR_BYTES = 66
private const val ED25519_SEED_BYTES = 32

// DER definite-length encoding thresholds.
private const val DER_SHORT_LEN_LIMIT = 0x80 // lengths below use the single-byte short form
private const val DER_ONE_BYTE_LIMIT = 0x100 // lengths below fit in one long-form byte (0x81 LL)

// ---------------------------------------------------------------------------
// PKCS#8 assembly for WebCrypto private-key import, built through the buffer API.
// Ed25519 (RFC 8410) is the fixed prefix + 32-byte seed. ECDSA (RFC 5915 wrapped in
// PKCS#8) is assembled with a tiny DER writer.
// ---------------------------------------------------------------------------

private fun pkcs8Ed25519Hex(seed: ReadBuffer): String {
    require(seed.remaining() == ED25519_SEED_BYTES) { "Ed25519 seed must be 32 bytes" }
    return "302e020100300506032b657004220420" + seed.toHexString()
}

/** Curve byte length for the private scalar (also the coordinate width). */
private fun ecScalarBytes(scheme: SignatureScheme): Int =
    when (scheme) {
        SignatureScheme.EcdsaP256 -> P256_SCALAR_BYTES
        SignatureScheme.EcdsaP384 -> P384_SCALAR_BYTES
        SignatureScheme.EcdsaP521 -> P521_SCALAR_BYTES
        SignatureScheme.Ed25519 -> error("not ECDSA")
    }

/** Named-curve OID DER bytes (the OBJECT IDENTIFIER value, without tag/len). */
private fun curveOidHex(scheme: SignatureScheme): String =
    when (scheme) {
        SignatureScheme.EcdsaP256 -> "2a8648ce3d030107" // 1.2.840.10045.3.1.7
        SignatureScheme.EcdsaP384 -> "2b81040022" // 1.3.132.0.34
        SignatureScheme.EcdsaP521 -> "2b81040023" // 1.3.132.0.35
        SignatureScheme.Ed25519 -> error("not ECDSA")
    }

private fun derLenHex(len: Int): String =
    when {
        len < DER_SHORT_LEN_LIMIT -> twoHex(len)
        len < DER_ONE_BYTE_LIMIT -> "81" + twoHex(len)
        else -> "82" + twoHex(len ushr BYTE_BITS) + twoHex(len and BYTE_MASK)
    }

private fun twoHex(v: Int): String = HEX[(v ushr NIBBLE_BITS) and NIBBLE_MASK].toString() + HEX[v and NIBBLE_MASK]

private fun derTlv(
    tagHex: String,
    valueHex: String,
): String = tagHex + derLenHex(valueHex.length / 2) + valueHex

private fun pkcs8EcdsaHex(
    scheme: SignatureScheme,
    scalar: ReadBuffer,
): String {
    val sbytes = ecScalarBytes(scheme)
    require(scalar.remaining() == sbytes) { "${scheme.schemeName} scalar must be $sbytes bytes" }
    val dHex = scalar.toHexString()

    // ECPrivateKey ::= SEQUENCE { version INTEGER(1), privateKey OCTET STRING(d) }
    val ecPrivateKey =
        derTlv(
            "30",
            derTlv("02", "01") + derTlv("04", dHex),
        )

    // AlgorithmIdentifier ::= SEQUENCE { id-ecPublicKey, namedCurve OID }
    val algId =
        derTlv(
            "30",
            derTlv("06", "2a8648ce3d0201") + derTlv("06", curveOidHex(scheme)),
        )

    // PrivateKeyInfo ::= SEQUENCE { version INTEGER(0), AlgorithmIdentifier, OCTET STRING(ECPrivateKey) }
    return derTlv(
        "30",
        derTlv("02", "00") + algId + derTlv("04", ecPrivateKey),
    )
}

private fun privateMaterialHex(key: SigningKey): String {
    val material = key.requireInMemoryMaterial()
    return when (key.scheme) {
        SignatureScheme.Ed25519 -> pkcs8Ed25519Hex(material)
        else -> pkcs8EcdsaHex(key.scheme, material)
    }
}

// ---------------------------------------------------------------------------
// Suspending API
// ---------------------------------------------------------------------------

internal actual suspend fun signAsyncPlatform(
    key: SigningKey,
    message: ReadBuffer,
    factory: BufferFactory,
): ReadBuffer {
    if (key.scheme == SignatureScheme.Ed25519 && !webCryptoEd25519Available()) {
        throw UnsupportedOperationException("Ed25519 is not available on this WebCrypto engine")
    }
    val sigHex = webCryptoSign(key.scheme, privateMaterialHex(key), message.toHexString())
    return factory.fromHexString(sigHex)
}

internal actual suspend fun verifyAsyncPlatform(
    key: VerifyKey,
    message: ReadBuffer,
    signature: ReadBuffer,
): Boolean {
    if (key.scheme == SignatureScheme.Ed25519 && !webCryptoEd25519Available()) {
        throw UnsupportedOperationException("Ed25519 is not available on this WebCrypto engine")
    }
    return webCryptoVerify(
        key.scheme,
        key.requireInMemoryMaterial().toHexString(),
        message.toHexString(),
        signature.toHexString(),
    )
}

actual suspend fun ed25519AsyncAvailable(): Boolean = webCryptoEd25519Available()

actual val supportsEcdsaSigningFromScalar: Boolean get() = true

internal actual suspend fun generateSigningKeyAsyncPlatform(
    scheme: SignatureScheme,
    factory: BufferFactory,
): SyncCapableSigningKey {
    if (scheme == SignatureScheme.Ed25519 && !webCryptoEd25519Available()) {
        throw UnsupportedOperationException("Ed25519 is not available on this WebCrypto engine")
    }
    val parts = webCryptoGenerateKeyPair(scheme).split(":")
    val verifyKey = verifyKeyOf(scheme, BufferFactory.Default.fromHexString(parts[1]))
    // Stage the secret private material in a wiped buffer; the import factory copies it into `factory`.
    val privBuf = secureScratch.fromHexString(parts[0])
    return try {
        signingKeyOf(scheme, privBuf, verifyKey, factory)
    } finally {
        privBuf.freeNativeMemory()
    }
}
