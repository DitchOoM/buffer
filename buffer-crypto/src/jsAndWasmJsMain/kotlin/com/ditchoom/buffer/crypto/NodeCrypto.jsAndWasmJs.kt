package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes

/*
 * Blocking crypto on js and wasmJs through Node's `node:crypto`, found at run time.
 *
 * WebCrypto is Promise-only, so in a browser the AES-GCM, signature and key-agreement capabilities
 * are async-only. Under Node the same engine also offers synchronous calls (`createCipheriv`,
 * `crypto.sign`, `createECDH`, `diffieHellman`). Each capability witness asks [nodeCryptoAvailable]
 * every time it is resolved: `true` gives the `Blocking` witness, `false` leaves the async-only
 * witness untouched, so a browser bundle behaves exactly as before.
 *
 * HOW A BROWSER BUNDLE NEVER SEES node:crypto. The module is fetched with
 * `process.getBuiltinModule('node:crypto')` (Node 20.16+ / 22.3+) and, on older Node, with
 * `process.mainModule.require('crypto')`. There is no `require(...)`, `import` or `import(...)` of
 * `crypto` anywhere in the output, so webpack, vite and esbuild find no dependency to resolve,
 * bundle, polyfill or warn about. `process` is only read behind `typeof process`, and a browser has
 * no `process.versions.node`, so the probe is false there.
 *
 * ONE JS BRIDGE FOR BOTH TARGETS. [NODE_CRYPTO_BRIDGE] is a single function expression used as the
 * body of `js(...)` on JS and of `@JsFun` on wasmJs, so the DER building and the node calls exist
 * once. It takes `Uint8Array`s and returns a `Uint8Array`, or `null` when node rejected the input
 * (bad tag, off-curve point, malformed key, failed verification): the Kotlin side maps `null` to
 * the same typed failure the other platforms raise, and a JS exception never crosses the boundary.
 *
 * KEY ZEROING ON NODE. The key bytes Kotlin holds are in the buffer's own memory, wiped by the
 * buffer's `close()`. The bridge makes the following extra copies, and wipes the ones it can
 * reach: the temporary DER blocks it builds for `createPrivateKey` are filled with zeros as soon
 * as the call returns, as are the raw-scalar outputs of key generation once Kotlin has copied
 * them. What it cannot wipe: OpenSSL's own copy inside a `KeyObject` or `ECDH` object (freed, and
 * cleansed by OpenSSL, when V8 collects the object) and any `Buffer` Node allocated internally
 * (for example the ciphertext `cipher.update` returns). In-memory secrecy on Node is therefore
 * better than the web hex path, which put keys in immutable Strings, but still best effort.
 */

// Operation numbers shared with the JS bridge below.
internal const val NODE_OP_AES_GCM_SEAL = 1
internal const val NODE_OP_AES_GCM_OPEN = 2
internal const val NODE_OP_AES_ECB_ENCRYPT = 3
internal const val NODE_OP_AES_ECB_DECRYPT = 4
internal const val NODE_OP_SIGN = 5
internal const val NODE_OP_VERIFY = 6
internal const val NODE_OP_GENERATE_SIGNING_KEY = 7
internal const val NODE_OP_GENERATE_KEY_AGREEMENT_KEY = 8
internal const val NODE_OP_DERIVE_SECRET = 9

/**
 * The JS function behind every node call: `(op, id, a, b, c, d) => Uint8Array | null`.
 * `id` is the curve or scheme number: 0 Ed25519 / X25519, 1 P-256, 2 P-384, 3 P-521.
 */
internal const val NODE_CRYPTO_BRIDGE: String = """
(op, id, a, b, c, d) => {
  const p = globalThis.process;
  const cr = (typeof p.getBuiltinModule === 'function')
    ? p.getBuiltinModule('node:crypto')
    : p.mainModule.require('crypto');
  const cat = (...xs) => { let n = 0; for (const x of xs) n += x.length; const o = new Uint8Array(n); let i = 0; for (const x of xs) { o.set(x, i); i += x.length; } return o; };
  const tlv = (t, ...xs) => {
    const body = cat(...xs), n = body.length;
    const l = n < 128 ? [n] : n < 256 ? [0x81, n] : [0x82, n >> 8, n & 255];
    return cat(Uint8Array.of(t), Uint8Array.from(l), body);
  };
  const ED = [0x2b, 0x65, 0x70], X = [0x2b, 0x65, 0x6e], EC = [0x2a, 0x86, 0x48, 0xce, 0x3d, 0x02, 0x01];
  const CURVES = [
    null,
    { name: 'prime256v1', oid: [0x2a, 0x86, 0x48, 0xce, 0x3d, 0x03, 0x01, 0x07], hash: 'sha256', n: 32 },
    { name: 'secp384r1', oid: [0x2b, 0x81, 0x04, 0x00, 0x22], hash: 'sha384', n: 48 },
    { name: 'secp521r1', oid: [0x2b, 0x81, 0x04, 0x00, 0x23], hash: 'sha512', n: 66 },
  ];
  const curve = CURVES[id];
  const signing = (op === 5 || op === 6 || op === 7);
  const algId = () => id === 0
    ? tlv(0x30, tlv(6, Uint8Array.from(signing ? ED : X)))
    : tlv(0x30, tlv(6, Uint8Array.from(EC)), tlv(6, Uint8Array.from(curve.oid)));
  const pad = (x, n) => { if (x.length >= n) return x; const o = new Uint8Array(n); o.set(x, n - x.length); return o; };
  // PKCS#8 for a raw private scalar/seed; the scalar is the LAST n bytes of the DER by construction.
  const privateKeyObject = (d) => {
    const n = id === 0 ? 32 : curve.n;
    const inner = id === 0 ? tlv(4, new Uint8Array(n)) : tlv(0x30, tlv(2, Uint8Array.of(1)), tlv(4, new Uint8Array(n)));
    const der = tlv(0x30, tlv(2, Uint8Array.of(0)), algId(), tlv(4, inner));
    der.set(d, der.length - n);
    try { return cr.createPrivateKey({ key: der, format: 'der', type: 'pkcs8' }); } finally { der.fill(0); }
  };
  const publicKeyObject = (pub) =>
    cr.createPublicKey({ key: tlv(0x30, algId(), tlv(3, cat(Uint8Array.of(0), pub))), format: 'der', type: 'spki' });
  // One arrow function per operation: Kotlin/JS drops the braces of a `case` block, so a shared switch scope
  // would redeclare the names.
  const aesGcmSeal = () => { // a=key b=iv c=aad|null d=plaintext -> ciphertext || tag
    const k = cr.createCipheriv('aes-' + (a.length * 8) + '-gcm', a, b, { authTagLength: 16 });
    if (c !== null) k.setAAD(c);
    const ct = k.update(d); k.final();
    const out = new Uint8Array(ct.length + 16);
    out.set(ct, 0); out.set(k.getAuthTag(), ct.length);
    ct.fill(0);
    return out;
  };
  const aesGcmOpen = () => { // a=key b=iv c=aad|null d=ciphertext || tag -> plaintext | null
    const n = d.length - 16;
    const k = cr.createDecipheriv('aes-' + (a.length * 8) + '-gcm', a, b, { authTagLength: 16 });
    k.setAuthTag(d.subarray(n));
    if (c !== null) k.setAAD(c);
    const pt = k.update(d.subarray(0, n));
    try { k.final(); } catch (e) { pt.fill(0); return null; }
    const out = new Uint8Array(pt.length); out.set(pt); pt.fill(0);
    return out;
  };
  const aesEcb = (encrypt) => { // a=key b=block
    const k = (encrypt ? cr.createCipheriv : cr.createDecipheriv)('aes-' + (a.length * 8) + '-ecb', a, null);
    k.setAutoPadding(false);
    const o = k.update(b); k.final();
    const out = new Uint8Array(o.length); out.set(o);
    return out;
  };
  const sign = () => { // a=private scalar/seed b=message -> signature (r||s for ECDSA)
    const key = privateKeyObject(a);
    const s = id === 0 ? cr.sign(null, b, key) : cr.sign(curve.hash, b, { key, dsaEncoding: 'ieee-p1363' });
    const out = new Uint8Array(s.length); out.set(s);
    return out;
  };
  const verify = () => { // a=public key b=message c=signature -> [1] when valid, null otherwise
    const key = publicKeyObject(a);
    const ok = id === 0 ? cr.verify(null, b, key, c) : cr.verify(curve.hash, b, { key, dsaEncoding: 'ieee-p1363' }, c);
    return ok ? Uint8Array.of(1) : null;
  };
  const generate = () => { // -> private scalar/seed || public key
    if (id !== 0) {
      const e = cr.createECDH(curve.name); e.generateKeys();
      const priv = pad(e.getPrivateKey(), curve.n), pub = e.getPublicKey(null, 'uncompressed');
      const out = cat(priv, pub); priv.fill(0);
      return out;
    }
    const kp = cr.generateKeyPairSync(op === 7 ? 'ed25519' : 'x25519', {
      privateKeyEncoding: { type: 'pkcs8', format: 'der' }, publicKeyEncoding: { type: 'spki', format: 'der' } });
    const out = cat(kp.privateKey.subarray(kp.privateKey.length - 32), kp.publicKey.subarray(kp.publicKey.length - 32));
    kp.privateKey.fill(0);
    return out;
  };
  const derive = () => { // a=private scalar b=peer public key -> raw secret
    if (id !== 0) {
      const e = cr.createECDH(curve.name); e.setPrivateKey(a);
      const s = e.computeSecret(b);
      const out = pad(new Uint8Array(s), curve.n); s.fill(0);
      return out;
    }
    const s = cr.diffieHellman({ privateKey: privateKeyObject(a), publicKey: publicKeyObject(b) });
    const out = new Uint8Array(s.length); out.set(s); s.fill(0);
    return out;
  };
  try {
    if (op === 1) return aesGcmSeal();
    if (op === 2) return aesGcmOpen();
    if (op === 3) return aesEcb(true);
    if (op === 4) return aesEcb(false);
    if (op === 5) return sign();
    if (op === 6) return verify();
    if (op === 7 || op === 8) return generate();
    if (op === 9) return derive();
    return null;
  } catch (e) {
    return null;
  }
}
"""

/** Whether this engine is Node with `node:crypto`: asked on every witness resolution, never cached. */
internal expect fun nodeCryptoAvailable(): Boolean

/**
 * A `Uint8Array` the bridge reads or returns. On js a view of the buffer's own memory; on wasmJs a
 * view over linear memory (valid only until the memory grows, i.e. for one synchronous bridge call).
 */
internal expect class NodeBytes {
    val size: Int

    /** Zero-fills the bytes this object owns (a result, or a staging copy); a view is left alone. */
    fun release()
}

/** The remaining bytes as [NodeBytes], position untouched. Views the memory when it can, else stages a copy. */
internal expect fun ReadBuffer.nodeBytes(): NodeBytes

/** One bridge call, or `null` if node rejected the input. */
internal expect fun nodeCrypto(
    op: Int,
    id: Int,
    a: NodeBytes? = null,
    b: NodeBytes? = null,
    c: NodeBytes? = null,
    d: NodeBytes? = null,
): NodeBytes?

/** Copies `length` bytes of `this` from `offset` to [dest] at its position and advances it. */
internal expect fun NodeBytes.writeTo(
    dest: WriteBuffer,
    offset: Int = 0,
    length: Int = size,
)

/** Runs [block] on the bytes of each buffer and releases every staging copy afterwards. */
internal inline fun <R> ReadBuffer.withNodeBytes(block: (NodeBytes) -> R): R {
    val bytes = nodeBytes()
    try {
        return block(bytes)
    } finally {
        bytes.release()
    }
}

/** The result of a bridge call as a fresh read-ready buffer from [factory], zeroed at the source. */
internal fun NodeBytes.toReadBuffer(
    factory: BufferFactory,
    offset: Int = 0,
    length: Int = size,
): PlatformBuffer {
    val out = factory.allocate(length.bytes)
    writeTo(out, offset, length)
    out.resetForRead()
    return out
}

/** Maps a null bridge result to a typed failure raised by [failure]. */
internal inline fun NodeBytes?.orFail(failure: () -> Throwable): NodeBytes = this ?: throw failure()
