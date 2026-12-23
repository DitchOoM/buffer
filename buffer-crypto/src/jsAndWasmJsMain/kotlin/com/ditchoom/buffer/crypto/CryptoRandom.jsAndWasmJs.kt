package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.WriteBuffer

/**
 * js/wasmJs CSPRNG backed by WebCrypto's `crypto.getRandomValues`. Unlike `SubtleCrypto`
 * (hashing/signing), `getRandomValues` is synchronous, so it satisfies the synchronous
 * [cryptoRandomInto] contract directly. Node 18+ exposes the same `globalThis.crypto`.
 */
actual fun cryptoRandomInto(dest: WriteBuffer) {
    // A word a call: both backends can take an Int from JavaScript without copying a typed array.
    while (dest.remaining() >= Int.SIZE_BYTES) dest.writeInt(cryptoRandomInt())
    val rest = dest.remaining()
    if (rest == 0) return
    var word = cryptoRandomInt()
    // per-byte: the last three bytes, too few for a word
    repeat(rest) {
        dest.writeByte(word.toByte())
        word = word ushr Byte.SIZE_BITS
    }
}

// cryptoRandomInt() is implemented per-leaf (jsMain / wasmJsMain) rather than here: each reuses a
// module-level Int32Array scratch to avoid a per-call typed-array allocation, and a properly-typed
// reused array can't be expressed in the shared jsAndWasmJs source set (the JS and Wasm typed-array
// bindings differ).
