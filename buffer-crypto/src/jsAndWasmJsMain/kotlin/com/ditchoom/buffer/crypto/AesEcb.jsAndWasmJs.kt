package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer

/*
 * js/wasmJs single-block AES (ECB).
 *
 * WebCrypto's SubtleCrypto exposes no ECB mode (only AES-GCM/CBC/CTR/KW), so a browser answers
 * [AesEcb.Unavailable]. Node has it synchronously (`createCipheriv('aes-128-ecb', key, null)` with
 * auto-padding off), found at run time: under Node the witness is [AesEcb.Blocking], which is what DTLS 1.3
 * record-number encryption (header protection) needs.
 */

/** [AesEcb.Blocking] under Node, [AesEcb.Unavailable] in a browser. */
actual val CryptoCapabilities.aesEcb: AesEcb
    get() = if (nodeCryptoAvailable()) AesEcb.Blocking(AesEcbBlockingOps) else AesEcb.Unavailable

internal actual fun aesEcbEncryptBlock(
    key: AesEcbKey,
    block: ReadBuffer,
    dest: WriteBuffer,
) = aesEcbBlock(NODE_OP_AES_ECB_ENCRYPT, key, block, dest)

internal actual fun aesEcbDecryptBlock(
    key: AesEcbKey,
    block: ReadBuffer,
    dest: WriteBuffer,
) = aesEcbBlock(NODE_OP_AES_ECB_DECRYPT, key, block, dest)

private fun aesEcbBlock(
    op: Int,
    key: AesEcbKey,
    block: ReadBuffer,
    dest: WriteBuffer,
) {
    val out =
        key.requireInMemoryMaterial().withNodeBytes { k ->
            block.withNodeBytes { b -> nodeCrypto(op, 0, k, b) }
        } ?: throw IllegalStateException("node:crypto refused the AES-ECB block")
    try {
        out.writeTo(dest)
    } finally {
        out.release()
    }
}
