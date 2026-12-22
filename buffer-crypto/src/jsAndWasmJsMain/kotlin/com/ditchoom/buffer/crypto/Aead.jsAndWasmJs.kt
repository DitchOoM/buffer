package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.toHexString

/*
 * js/wasmJs AEAD.
 *
 * AES-GCM is provided only through the asynchronous WebCrypto path: SubtleCrypto.encrypt /
 * decrypt are Promise-based, so there is no synchronous AES-GCM on the web — the aesGcm witness
 * is false and the sync expect funs throw. Use aesGcmSealAsync / aesGcmOpenAsync, which await
 * WebCrypto.
 *
 * ChaCha20-Poly1305 is not part of WebCrypto (w3c/webcrypto#223) and is never polyfilled:
 * the chaChaPoly witness is Unavailable and every ChaCha entry point — sync and
 * async — throws UnsupportedOperationException.
 *
 * The bridge marshals key/nonce/AAD/data as lowercase hex strings to the per-target WebCrypto
 * shim and parses a hex result back, so the same jsAndWasmJsMain logic compiles for both the JS
 * and the Wasm backend without typed-array interop differences leaking in. No ByteArray crosses
 * the boundary, and the tag stays attached to the ciphertext (WebCrypto appends it), so
 * plaintext is only produced after WebCrypto verifies it.
 *
 * ZEROIZATION LIMITATION (documented, accepted): the hex marshalling means key material (and
 * plaintext) transits the boundary as immutable JS Strings, which cannot be wiped — the copies
 * live on the GC heap until collected. WebCrypto additionally copies the bytes into
 * engine-internal key state that Kotlin also cannot wipe, so switching the bridge to Int8Array
 * would narrow but not close the exposure. In-memory secrecy on the web targets is therefore
 * best-effort only; the wipe-on-close contract of SecureBuffer applies to the Kotlin-side
 * buffers, not to these boundary copies.
 */

private const val NO_CHACHA_POLY = "ChaCha20-Poly1305 is not part of WebCrypto and is not polyfilled"

/**
 * AES-GCM: [Aead.Blocking] under Node (`node:crypto`, found at run time, see NodeCrypto.jsAndWasmJs.kt),
 * [Aead.AsyncOnly] everywhere else (WebCrypto `SubtleCrypto` is Promise-based, so a browser stays async).
 */
actual val CryptoCapabilities.aesGcm: Aead<AesGcmKey, SyncCapableAesGcmKey>
    get() = if (nodeCryptoAvailable()) Aead.Blocking(AesGcmBlockingOps) else Aead.AsyncOnly(AesGcmAsyncOps)

/** ChaCha20-Poly1305 is not part of WebCrypto and is never polyfilled. */
actual val CryptoCapabilities.chaChaPoly: OptionalAead<ChaChaPolyKey> get() = OptionalAead.Unavailable

/**
 * Node `createCipheriv('aes-{128,256}-gcm')`. Inputs are viewed in place (js) or viewed over linear memory
 * (wasmJs); the one copy is `ciphertext || tag` from node's result into [dest].
 */
internal actual fun aesGcmSeal(
    key: AesGcmKey,
    nonce: ReadBuffer,
    aad: ReadBuffer?,
    plaintext: ReadBuffer,
    dest: WriteBuffer,
) {
    requireNodeNonce(nonce)
    require(dest.remaining() >= plaintext.remaining() + AEAD_TAG_BYTES) {
        "dest needs ${plaintext.remaining() + AEAD_TAG_BYTES} bytes remaining, has ${dest.remaining()}"
    }
    val sealed =
        key.requireInMemoryMaterial().withNodeBytes { k ->
            nonce.withNodeBytes { iv ->
                withOptionalNodeBytes(aad) { ad ->
                    plaintext.withNodeBytes { pt -> nodeCrypto(NODE_OP_AES_GCM_SEAL, 0, k, iv, ad, pt) }
                }
            }
        } ?: throw IllegalStateException("node:crypto refused AES-GCM seal")
    try {
        sealed.writeTo(dest)
    } finally {
        sealed.release()
    }
}

/**
 * Node `createDecipheriv('aes-{128,256}-gcm')`. The plaintext node returns before `final()` has checked the tag
 * never leaves the bridge: it is released only if `final()` succeeded, otherwise zeroed there and `null` comes
 * back, which becomes the opaque [VerificationFailed]; nothing is written to [dest].
 */
internal actual fun aesGcmOpen(
    key: AesGcmKey,
    nonce: ReadBuffer,
    aad: ReadBuffer?,
    ciphertextAndTag: ReadBuffer,
    dest: WriteBuffer,
) {
    requireNodeNonce(nonce)
    require(ciphertextAndTag.remaining() >= AEAD_TAG_BYTES) {
        "ciphertext+tag must be at least $AEAD_TAG_BYTES bytes, was ${ciphertextAndTag.remaining()}"
    }
    require(dest.remaining() >= ciphertextAndTag.remaining() - AEAD_TAG_BYTES) {
        "dest needs ${ciphertextAndTag.remaining() - AEAD_TAG_BYTES} bytes remaining, has ${dest.remaining()}"
    }
    val opened =
        key.requireInMemoryMaterial().withNodeBytes { k ->
            nonce.withNodeBytes { iv ->
                withOptionalNodeBytes(aad) { ad ->
                    ciphertextAndTag.withNodeBytes { ct -> nodeCrypto(NODE_OP_AES_GCM_OPEN, 0, k, iv, ad, ct) }
                }
            }
        } ?: throw VerificationFailed()
    try {
        opened.writeTo(dest)
    } finally {
        opened.release()
    }
}

private fun requireNodeNonce(nonce: ReadBuffer) {
    require(nonce.remaining() == AEAD_NONCE_BYTES) { "nonce must be $AEAD_NONCE_BYTES bytes, was ${nonce.remaining()}" }
}

/** Runs [block] with the bytes of [buffer] (or `null` for no buffer), releasing any staging copy. */
internal inline fun <R> withOptionalNodeBytes(
    buffer: ReadBuffer?,
    block: (NodeBytes?) -> R,
): R = if (buffer == null) block(null) else buffer.withNodeBytes { block(it) }

internal actual fun chaChaPolySeal(
    key: ChaChaPolyKey,
    nonce: ReadBuffer,
    aad: ReadBuffer?,
    plaintext: ReadBuffer,
    dest: WriteBuffer,
): Unit = throw UnsupportedOperationException(NO_CHACHA_POLY)

internal actual fun chaChaPolyOpen(
    key: ChaChaPolyKey,
    nonce: ReadBuffer,
    aad: ReadBuffer?,
    ciphertextAndTag: ReadBuffer,
    dest: WriteBuffer,
): Unit = throw UnsupportedOperationException(NO_CHACHA_POLY)

internal actual suspend fun aesGcmSealWithNonceAsync(
    key: AesGcmKey,
    nonce: ReadBuffer,
    aad: ReadBuffer?,
    plaintext: ReadBuffer,
    factory: BufferFactory,
): PlatformBuffer {
    require(nonce.remaining() == AEAD_NONCE_BYTES) {
        "nonce must be $AEAD_NONCE_BYTES bytes, was ${nonce.remaining()}"
    }
    val ctTagHex =
        webCryptoAesGcmEncrypt(
            keyHex = key.requireInMemoryMaterial().toHexString(),
            ivHex = nonce.toHexString(),
            aadHex = aad?.toHexString() ?: "",
            plaintextHex = plaintext.toHexString(),
        )
    val out = factory.allocate((plaintext.remaining() + AEAD_TAG_BYTES).bytes)
    out.writeHex(ctTagHex)
    out.resetForRead()
    return out
}

internal actual suspend fun aesGcmOpenWithNonceAsync(
    key: AesGcmKey,
    nonce: ReadBuffer,
    aad: ReadBuffer?,
    ciphertextAndTag: ReadBuffer,
    factory: BufferFactory,
): PlatformBuffer {
    require(nonce.remaining() == AEAD_NONCE_BYTES) {
        "nonce must be $AEAD_NONCE_BYTES bytes, was ${nonce.remaining()}"
    }
    val ptHex =
        webCryptoAesGcmDecrypt(
            keyHex = key.requireInMemoryMaterial().toHexString(),
            ivHex = nonce.toHexString(),
            aadHex = aad?.toHexString() ?: "",
            ciphertextAndTagHex = ciphertextAndTag.toHexString(),
        ) ?: throw VerificationFailed()
    val out = factory.allocate(maxOf(0, ciphertextAndTag.remaining() - AEAD_TAG_BYTES).bytes)
    out.writeHex(ptHex)
    out.resetForRead()
    return out
}

// =============================================================================
// hex marshalling (shared js/wasmJs)
// =============================================================================

private const val HEX_RADIX = 16
private const val NIBBLE_BITS = 4

/** Writes the bytes decoded from a lowercase/uppercase hex string at the buffer's position. */
internal fun WriteBuffer.writeHex(hex: String) {
    var i = 0
    while (i < hex.length) {
        val hi = hex[i].digitToInt(HEX_RADIX)
        val lo = hex[i + 1].digitToInt(HEX_RADIX)
        writeByte(((hi shl NIBBLE_BITS) or lo).toByte())
        i += 2
    }
}

/**
 * Per-target WebCrypto AES-GCM encrypt: takes hex inputs, returns hex `ciphertext ‖ tag`
 * (WebCrypto appends the 16-byte tag). Awaits the `SubtleCrypto.encrypt` Promise.
 */
internal expect suspend fun webCryptoAesGcmEncrypt(
    keyHex: String,
    ivHex: String,
    aadHex: String,
    plaintextHex: String,
): String

/**
 * Per-target WebCrypto AES-GCM decrypt: takes hex `ciphertext ‖ tag` and returns the hex
 * plaintext, or `null` if WebCrypto rejects the tag (which the caller turns into the opaque
 * [VerificationFailed]). WebCrypto verifies the tag inside `decrypt`, so plaintext is produced
 * only on success.
 */
internal expect suspend fun webCryptoAesGcmDecrypt(
    keyHex: String,
    ivHex: String,
    aadHex: String,
    ciphertextAndTagHex: String,
): String?
